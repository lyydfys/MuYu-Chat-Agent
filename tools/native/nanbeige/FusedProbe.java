import com.google.ai.edge.litert.*;
import java.io.*;
import java.util.*;

/** Short isolated numerical and timing smoke. No production state or generation settings. */
public final class FusedProbe implements AutoCloseable {
    private static final int WIDTH = 3072, LENGTH = 128, HEAD = 128;
    private final List<DecoderProbe> graphs = new ArrayList<>();
    final float[][] cache;
    private final float[] cos = new float[HEAD], sin = new float[HEAD], bias = new float[LENGTH];
    private final RandomAccessFile embedding;
    private final float[] scale, embedScale;
    private final String dir;

    FusedProbe(String dir) throws Exception {
        this(dir,true);
    }

    FusedProbe(String dir,boolean allocateCache) throws Exception {
        cache=allocateCache?new float[88][8*(LENGTH-1)*HEAD]:null;
        this.dir = dir;
        scale = DecoderProbe.read(dir+"/normalization.f32");
        embedScale = DecoderProbe.read(dir+"/embed.scales");
        embedding = new RandomAccessFile(dir+"/embed.u8","r");
    }

    public void close() throws Exception {
        try {
            for (DecoderProbe layer: graphs) layer.close();
        } finally {
            embedding.close();
        }
    }

    void load(Environment env, CompiledModel.Options options) throws Exception {
        load(env,options,true);
    }

    void load(Environment env, CompiledModel.Options options, boolean single) throws Exception {
        for (int i=0; i<33; i++) {
            if (!single && i<11) continue;
            String name = i<11 ? "b1_"+(2*i) : i<22 ? "b64_"+(2*(i-11)) : "head"+(i-22);
            graphs.add(new DecoderProbe(env,options,dir+"/"+name+".aot"));
            System.err.println("NBG READY "+name);
        }
    }

    float[] lookup(int id) throws IOException {
        if (id<0 || id>=166144) throw new IllegalArgumentException("token");
        byte[] buf = new byte[WIDTH];
        embedding.seek((long)id*buf.length);
        embedding.readFully(buf);
        float[] x = new float[WIDTH];
        for (int i=0; i<WIDTH; i++)
            x[i] = ((buf[i]&255)-128)*embedScale[id];
        return x;
    }

    void normalize(float[] x) {
        double sum=0;
        for (float value:x) sum+=value*value;
        double inv=1/Math.sqrt(sum/WIDTH+1e-5);
        for (int i=0; i<WIDTH; i++) x[i]=(float)(x[i]*inv*scale[i]);
    }

    private void position(int pos) {
        if (pos<0 || pos>=LENGTH) throw new IllegalArgumentException("position");
        Arrays.fill(bias,-10000);
        Arrays.fill(bias,0,pos,0);
        bias[LENGTH-1]=0;
        for (int i=0; i<HEAD; i++) {
            double angle=pos*Math.pow(120000000.,-(i%64)/64.);
            cos[i]=(float)Math.cos(angle);
            sin[i]=(float)Math.sin(angle);
        }
    }

    private void append(int slot, int pos, float[] value) {
        if (pos==LENGTH-1) return;
        for (int h=0; h<8; h++)
            System.arraycopy(value,h*HEAD,cache[slot],(h*(LENGTH-1)+pos)*HEAD,HEAD);
    }

    int step(int token,int pos,boolean logits) throws Exception {
        long start=System.nanoTime();
        float[] x=lookup(token);
        position(pos);
        for (int i=0; i<22; i++) {
            int base=i*4;
            float[][] result=graphs.get(i%11).run(x,cos,sin,bias,cache[base],cache[base+1],
                                                  cache[base+2],cache[base+3]);
            x=result[0];
            for (int j=0;j<4;j++) append(base+j,pos,result[j+1]);
            if (i%11==10) normalize(x);
        }
        return finish(start,x,pos,logits);
    }

    int prefill(int[] tokens) throws Exception {
        long start=System.nanoTime();
        float[] x=new float[64*WIDTH];
        float[] c=new float[64*HEAD], s=new float[64*HEAD], mask=new float[64*6*64];
        for (int t=0;t<64;t++) {
            position(t);
            System.arraycopy(lookup(tokens[Math.min(t,tokens.length-1)]),0,x,t*WIDTH,WIDTH);
            System.arraycopy(cos,0,c,t*HEAD,HEAD);
            System.arraycopy(sin,0,s,t*HEAD,HEAD);
            for (int h=0;h<6;h++) {
                int row=(t*6+h)*64;
                Arrays.fill(mask,row+t+1,row+64,-10000);
            }
        }
        for (int i=0;i<22;i++) {
            float[][] result=graphs.get(graphs.size()-22+i%11).run(x,c,s,mask);
            x=result[0];
            for (int j=0;j<4;j++)
                for (int h=0;h<8;h++)
                    System.arraycopy(result[j+1],h*64*HEAD,cache[4*i+j],h*(LENGTH-1)*HEAD,tokens.length*HEAD);
            if (i%11==10) {
                float[] row=new float[WIDTH];
                for (int t=0;t<64;t++) {
                    System.arraycopy(x,t*WIDTH,row,0,WIDTH);
                    normalize(row);
                    System.arraycopy(row,0,x,t*WIDTH,WIDTH);
                }
            }
        }
        int last=tokens.length-1;
        return finish(start,Arrays.copyOfRange(x,last*WIDTH,(last+1)*WIDTH),last,true);
    }

    private int finish(long start,float[] x,int pos,boolean logits) throws Exception {
        long body=System.nanoTime();
        if (!logits) return -1;
        int id=-1;
        float best=Float.NEGATIVE_INFINITY;
        for (int i=0; i<11; i++) {
            float[] scores=graphs.get(graphs.size()-11+i).run(x)[0];
            if (scores.length!=Math.min(16384,166144-16384*i)) throw new AssertionError("vocab");
            for (int j=0; j<scores.length; j++) {
                if (!Float.isFinite(scores[j])) throw new ArithmeticException("nonfinite");
                if (scores[j]>best) {
                    best=scores[j];
                    id=i*16384+j;
                }
            }
        }
        System.err.println("NBG STEP pos="+pos+" id="+id+" score="+best+" bodyMs="+
                (body-start)/1e6+" headMs="+(System.nanoTime()-body)/1e6);
        return id;
    }

    public static void main(String[] args) throws Exception {
        String dir=args[0];
        for (String name:new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(dir+"/lib"+name+".so");
        CompiledModel.Options options=new CompiledModel.Options(Accelerator.NPU);
        options.setQualcommOptions(new CompiledModel.QualcommOptions(null,null,null,null,null,null,null,
            CompiledModel.QualcommOptions.HtpPerformanceMode.valueOf(args[2]),
            null,null,null,null,null,null,null,null,null,null));
        int limit=Integer.parseInt(args[3]);
        int n=args.length-4;
        if (n<1 || n>64 || limit<1 || n+limit-1>LENGTH) throw new IllegalArgumentException("context");
        long start=System.nanoTime();
        try (Environment env=Environment.create(Collections.singletonMap(
                Environment.Option.DispatchLibraryDir,dir)); FusedProbe p=new FusedProbe(dir)) {
            p.load(env,options);
            long loaded=System.nanoTime();
            int[] tokens=new int[n];
            for (int i=0;i<n;i++) tokens[i]=Integer.parseInt(args[4+i]);
            int next=p.prefill(tokens);
            long first=System.nanoTime();
            int generated=1;
            while (generated<limit && next!=166101) {
                next=p.step(next,n+generated-1,true);
                generated++;
            }
            long end=System.nanoTime();
            System.err.println("NBG DONE loadMs="+(loaded-start)/1e6+" ttftMs="+(first-loaded)/1e6+
                    " tokens="+generated+" decode="+(generated-1)*1e9/(end-first)+" total="+generated*1e9/(end-loaded));
        }
    }
}


