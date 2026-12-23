import com.google.ai.edge.litert.*;
import java.util.*;

/** Benchmark draft-only Top-16 extraction. Verification still needs the full head. */
public final class DraftHeadProbe implements AutoCloseable {
    private static final int V=166144, SHARD=16384, K=16;
    private final List<DecoderProbe> graphs=new ArrayList<>();
    private final float[] best=new float[8*K];
    private final int[] ids=new int[8*K];

    void resetScores() { Arrays.fill(best,Float.NEGATIVE_INFINITY); }
    int token(int row,int rank) { return ids[row*K+rank]; }
    float score(int row,int rank) { return best[row*K+rank]; }

    public void close() {
        for (DecoderProbe graph:graphs) graph.close();
    }

    static int offset(int shard) {
        return shard==11 ? V-SHARD : SHARD*shard;
    }

    void scan(float[] logits,int shard) {
        int width=Math.min(SHARD,V-offset(shard));
        if (logits.length!=8*width) throw new IllegalArgumentException("head shape");
        for (int row=0;row<7;row++) {
            int base=row*K, end=base+K-1;
            for (int col=0;col<width;col++) {
                float score=logits[row*width+col];
                if (!Float.isFinite(score)) throw new ArithmeticException("nonfinite score");
                if (score<=best[end]) continue;
                int at=end;
                while (at>base && score>best[at-1]) {
                    best[at]=best[at-1];
                    ids[at]=ids[at-1];
                    at--;
                }
                best[at]=score;
                ids[at]=offset(shard)+col;
            }
        }
    }

    void project(float[] x,int size) throws Exception {
        Arrays.fill(best,Float.NEGATIVE_INFINITY);
        if (size==V) {
            for (int j=0;j<11;j++) scan(graphs.get(j).run(x)[0],j);
        } else {
            for (int j=0;j<size/SHARD-1;j++) scan(graphs.get(j).run(x)[0],j);
            scan(graphs.get(11).run(x)[0],11);
        }
    }

    void checkTail(float[] x) throws Exception {
        float[] actual=graphs.get(11).run(x)[0];
        float[] ref=new float[actual.length];
        int small=V%SHARD;
        float[] a=graphs.get(9).run(x)[0], b=graphs.get(10).run(x)[0];
        for (int row=0;row<8;row++) {
            System.arraycopy(a,row*SHARD+small,ref,row*SHARD,SHARD-small);
            System.arraycopy(b,row*small,ref,row*SHARD+SHARD-small,small);
        }
        double error=DecoderProbe.diff(actual,ref);
        System.err.println("NBV tailL2="+error);
        if (!(error<0.02)) throw new AssertionError("tail mismatch");
    }

    void measure(float[] x) throws Exception {
        checkTail(x);
        int[] sizes={V,32768,65536,98304};
        double[][] times=new double[4][20];
        for (int i=-4;i<20;i++) for (int j=0;j<4;j++) {
            int slot=(i+j)&3;
            long start=System.nanoTime();
            project(x,sizes[slot]);
            if (i>=0) times[slot][i]=(System.nanoTime()-start)/1e6;
            int cutoff=sizes[slot]-SHARD;
            for (int k=0;k<7*K;k++) {
                if (ids[k]<0 || ids[k]>=V || !Float.isFinite(best[k]) ||
                    (sizes[slot]!=V && ids[k]>=cutoff && ids[k]<V-SHARD))
                    throw new AssertionError("invalid candidate");
            }
        }
        for (int i=0;i<4;i++) {
            double[] t=times[i];
            Arrays.sort(t);
            System.err.println("NBV size="+sizes[i]+" medianMs="+(t[9]+t[10])/2+" p90Ms="+t[17]);
        }
    }

    public static void main(String[] args) throws Exception {
        String dir=args[0];
        for (String name:new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(dir+"/lib"+name+".so");
        CompiledModel.Options options=new CompiledModel.Options(Accelerator.NPU);
        options.setQualcommOptions(new CompiledModel.QualcommOptions(null,null,null,null,null,null,null,
            CompiledModel.QualcommOptions.HtpPerformanceMode.BURST,null,null,null,null,null,null,null,null,null,null));
        try (Environment env=Environment.create(Collections.singletonMap(Environment.Option.DispatchLibraryDir,dir));
             DraftHeadProbe probe=new DraftHeadProbe()) {
            for (int i=0;i<12;i++) {
                String name=i==11 ? "draft8_tail" : "tree8_"+i;
                probe.graphs.add(new DecoderProbe(env,options,dir+"/"+name+".aot"));
            }
            probe.measure(DecoderProbe.read(dir+"/sample.f32"));
        }
    }
}
