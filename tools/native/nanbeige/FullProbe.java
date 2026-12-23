import com.google.ai.edge.litert.*;
import java.io.*;
import java.util.*;

/** Short isolated numerical and timing smoke. No production state or generation settings. */
public final class FullProbe implements AutoCloseable {
    private static final int WIDTH = 3072, LENGTH = 128, HEAD = 128;
    private final List<DecoderProbe> graphs = new ArrayList<>();
    private final float[][] cache = new float[88][8*(LENGTH-1)*HEAD];
    private final float[] cos = new float[HEAD], sin = new float[HEAD], bias = new float[LENGTH];
    private final RandomAccessFile embedding;
    private final float[] scale, embedScale;
    private final String dir;

    FullProbe(String dir) throws Exception {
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
        for (int i=0; i<33; i++) {
            String name = i<22 ? "layer"+i : "head"+(i-22);
            graphs.add(new DecoderProbe(env,options,dir+"/"+name+".aot"));
            System.err.println("NBG READY "+name);
        }
    }

    private float[] lookup(int id) throws IOException {
        if (id<0 || id>=166144) throw new IllegalArgumentException("token");
        byte[] buf = new byte[WIDTH];
        embedding.seek((long)id*buf.length);
        embedding.readFully(buf);
        float[] x = new float[WIDTH];
        for (int i=0; i<WIDTH; i++)
            x[i] = ((buf[i]&255)-128)*embedScale[id];
        return x;
    }

    private void normalize(float[] x) {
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

    private int step(int token,int pos,boolean logits) throws Exception {
        long start=System.nanoTime();
        float[] x=lookup(token);
        position(pos);
        for (int i=0; i<44; i++) {
            float[][] result=graphs.get(i%22).run(x,cos,sin,bias,cache[2*i],cache[2*i+1]);
            x=result[0];
            float peak=0;
            for (float f:x) peak=Math.max(peak,Math.abs(f));
            if (pos==0) System.err.println("NBG PEAK layer="+i+" value="+peak);
            if (!Float.isFinite(peak)) throw new ArithmeticException("layer "+i+" pos "+pos);
            append(2*i,pos,result[1]);
            append(2*i+1,pos,result[2]);
            if (i%22==21) normalize(x);
        }
        long body=System.nanoTime();
        if (!logits) return -1;
        int id=-1;
        float best=Float.NEGATIVE_INFINITY;
        for (int i=0; i<11; i++) {
            float[] scores=graphs.get(i+22).run(x)[0];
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
        if (n<1 || limit<1 || n+limit-1>LENGTH) throw new IllegalArgumentException("context");
        long start=System.nanoTime();
        try (Environment env=Environment.create(Collections.singletonMap(
                Environment.Option.DispatchLibraryDir,dir)); FullProbe p=new FullProbe(dir)) {
            p.load(env,options);
            long loaded=System.nanoTime();
            int next=-1;
            for (int i=0; i<n; ++i) next=p.step(Integer.parseInt(args[4+i]),i,i==n-1);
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


