import com.google.ai.edge.litert.*;
import java.util.*;

/** Isolated greedy verification over four causal positions. */
public final class FastProbe implements AutoCloseable {
    private final FusedProbe model;
    private final List<DecoderProbe> groups=new ArrayList<>();
    private final float[][] past=new float[88][8*124*128];
    private final float[][] pending=new float[88][];
    private final float[] bias=new float[24*128];
    private final float[] cos=new float[512], sin=new float[512];
    private final int[] block=new int[4];
    private final boolean compact=System.getenv("NB_COMPACT")!=null;
    private int rounds, drafted, accepted;

    FastProbe(String dir) throws Exception {
        model=new FusedProbe(dir);
    }

    public void close() throws Exception {
        try {
            for (DecoderProbe group:groups) group.close();
        } finally {
            model.close();
        }
    }

    private void load(Environment env, CompiledModel.Options options, String dir) throws Exception {
        model.load(env,options,!compact);
        for (int i=0;i<22;i++) {
            String name=i<11 ? "b4_"+2*i : "vhd4"+(i-11);
            groups.add(new DecoderProbe(env,options,dir+"/"+name+".aot"));
            System.err.println("NBH READY "+name);
        }
    }

    private int[] project(float[] x) throws Exception {
        int[] ids=new int[4];
        float[] best=new float[4];
        Arrays.fill(best,Float.NEGATIVE_INFINITY);
        for (int i=0;i<11;i++) {
            int width=Math.min(16384,166144-i*16384);
            float[] scores=groups.get(11+i).run(x)[0];
            if (scores.length!=4*width) throw new AssertionError("vocabulary");
            for (int t=0;t<4;t++) for (int j=0;j<width;j++) {
                float value=scores[t*width+j];
                if (!Float.isFinite(value)) throw new ArithmeticException("invalid logits");
                if (value>best[t]) {
                    best[t]=value;
                    ids[t]=i*16384+j;
                }
            }
        }
        return ids;
    }

    private int[] verify(int pos) throws Exception {
        LookupDraft.mask(bias,pos);
        float[] x=new float[4*3072];
        for (int t=0;t<4;t++) {
            System.arraycopy(model.lookup(block[t]),0,x,t*3072,3072);
            for (int j=0;j<128;j++) {
                double angle=(pos+t)*Math.pow(120000000.,-(j%64)/64.);
                cos[t*128+j]=(float)Math.cos(angle);
                sin[t*128+j]=(float)Math.sin(angle);
            }
        }
        for (int i=0;i<22;i++) {
            int base=4*i;
            for (int j=base;j<base+4;j++) for (int h=0;h<8;h++)
                System.arraycopy(model.cache[j],h*127*128,past[j],h*124*128,pos*128);
            float[][] result=groups.get(i%11).run(x,cos,sin,bias,past[base],past[base+1],
                                                  past[base+2],past[base+3]);
            x=result[0];
            System.arraycopy(result,1,pending,base,4);
            if (i%11==10) for (int t=0;t<4;t++) {
                float[] row=Arrays.copyOfRange(x,3072*t,3072*(t+1));
                model.normalize(row);
                System.arraycopy(row,0,x,3072*t,3072);
            }
        }
        return project(x);
    }

    private int advance(int[] history,int size,int remaining,boolean force) throws Exception {
        int pos=size-1;
        int proposals=LookupDraft.propose(history,size,block);
        if (!compact && (pos>124 || (!force && (proposals==0 || remaining==1)))) {
            history[size]=model.step(history[pos],pos,true);
            return 1;
        }
        if (pos>124) throw new IllegalArgumentException("compact context");
        long start=System.nanoTime();
        int[] predictions=verify(pos);
        int rows=LookupDraft.commit(block,proposals,predictions,remaining);
        int keep=Math.min(rows,127-pos);
        for (int j=0;j<88;j++) for (int h=0;h<8;h++)
            System.arraycopy(pending[j],h*512,model.cache[j],(h*127+pos)*128,keep*128);
        System.arraycopy(predictions,0,history,size,rows);
        rounds++;
        drafted+=proposals;
        accepted+=rows-1;
        System.err.println("NBH verifyMs="+(System.nanoTime()-start)/1e6+" proposed="+proposals+" rows="+rows);
        return rows;
    }

    public static void main(String[] args) throws Exception {
        String dir=args[0];
        int limit=Integer.parseInt(args[2]), n=args.length-3;
        if (limit<1 || n<1 || n>64 || limit>129-n) throw new IllegalArgumentException("length");
        int[] history=new int[129];
        for (int i=0;i<n;i++) history[i]=Integer.parseInt(args[3+i]);
        for (String name:new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(dir+"/lib"+name+".so");
        CompiledModel.Options options=new CompiledModel.Options(Accelerator.NPU);
        options.setQualcommOptions(new CompiledModel.QualcommOptions(null,null,null,null,null,null,null,
            CompiledModel.QualcommOptions.HtpPerformanceMode.BURST,null,null,null,null,null,null,null,null,null,null));
        boolean force=System.getenv("NB_FORCE_VERIFY")!=null;
        long start=System.nanoTime();
        try (Environment env=Environment.create(Collections.singletonMap(Environment.Option.DispatchLibraryDir,dir));
             FastProbe p=new FastProbe(dir)) {
            if (p.compact && n+limit-2>124) throw new IllegalArgumentException("compact context");
            p.load(env,options,dir);
            long loaded=System.nanoTime();
            history[n]=p.model.prefill(Arrays.copyOf(history,n));
            long first=System.nanoTime();
            int generated=1;
            while (generated<limit && history[n+generated-1]!=166101)
                generated+=p.advance(history,n+generated,limit-generated,force);
            long end=System.nanoTime();
            System.err.println("NBH ids="+Arrays.toString(Arrays.copyOfRange(history,n,n+generated)));
            System.err.println("NBH DONE loadMs="+(loaded-start)/1e6+" ttftMs="+(first-loaded)/1e6+
                " tokens="+generated+" decode="+(generated-1)*1e9/Math.max(1,end-first)+
                " total="+generated*1e9/(end-loaded)+" rounds="+p.rounds+" drafted="+p.drafted+" accepted="+p.accepted);
        }
    }
}
