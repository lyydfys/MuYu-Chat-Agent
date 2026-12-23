import com.google.ai.edge.litert.*;
import java.util.*;

/** One process owns the target, draft, token mapping and all 44 independent KV banks. */
public final class JointProbe implements AutoCloseable {
    private final List<DecoderProbe> graphs=new ArrayList<>();
    private final DecoderProbe[] pairs=new DecoderProbe[11],heads=new DecoderProbe[12],draft=new DecoderProbe[5];
    private DecoderProbe prefix,gate;
    private final DraftHeadProbe top=new DraftHeadProbe();
    private final DraftTree tree;
    private final FusedProbe embeddings;
    private final TargetKV cache;
    private final float[][] pending=new float[88][];
    private final SelectorFit selector;
    private final boolean fused=flag("NB_FUSED");
    private final boolean dynamic=flag("NB_DYNAMIC");
    private final boolean full=flag("NB_FULL");
    private final boolean compact=flag("NB_HALF");
    private static boolean flag(String key) { return "1".equals(System.getenv(key)); }
    private final float[][] draftCache=new float[10][8*128*128];
    private final float[][] taps=new float[5][];
    private final float[] packed=new float[8*15360];
    private final float[] cos=new float[1024],sin=new float[1024],mask=new float[48*136];
    private final int[] tokens=new int[8],parents=new int[8];
    private final String dir;
    private final boolean speculative;
    private long prefixTime,draftTime,headTime,treeTime,verifyTime;
    private int rounds;

    JointProbe(String dir,boolean speculative) throws Exception {
        this.dir=dir;
        this.speculative=speculative;
        tree=speculative?new DraftTree(dir):null;
        cache=new TargetKV(dir,compact);
        embeddings=new FusedProbe(dir,false);
        try {
            selector=new SelectorFit(dir,flag("NB_COLLECT"),flag("NB_FIT"));
        } catch (Throwable e) {
            embeddings.close();
            throw e;
        }
    }

    public void close() throws Exception {
        try {
            for (DecoderProbe graph:graphs) graph.close();
        } finally {
            try { selector.close(); } finally { embeddings.close(); }
        }
    }

    DecoderProbe open(Environment env,CompiledModel.Options opt,String name) throws Exception {
        DecoderProbe graph=new DecoderProbe(env,opt,dir+"/"+name+".aot");
        graphs.add(graph);
        return graph;
    }

    void load(Environment env,CompiledModel.Options opt,String bits) throws Exception {
        for (int j=0;j<11;j++) pairs[j]=open(env,opt,(fused?"ffp2_8_":"tap2_8_")+2*j);
        for (int j=0;j<11;j++) heads[j]=open(env,opt,"tree8_"+j);
        if (!speculative) return;
        heads[11]=open(env,opt,"draft8_tail");
        prefix=open(env,opt,"prefix");
        gate=open(env,opt,"gate");
        for (int j=0;j<5;j++) draft[j]=open(env,opt,"df"+bits.charAt(j)+"_"+j);
    }

    void angles(int pos,int[] depth) {
        for (int t=0;t<8;t++) for (int j=0;j<128;j++) {
            double a=(pos+(depth==null?t:depth[t]))*Math.pow(120000000.,-(j%64)/64.);
            cos[t*128+j]=(float)Math.cos(a);
            sin[t*128+j]=(float)Math.sin(a);
        }
    }

    float[] lookup() throws Exception {
        float[] x=new float[8*3072];
        for (int t=0;t<8;t++) System.arraycopy(embeddings.lookup(tokens[t]),0,x,t*3072,3072);
        return x;
    }

    float[] target(int pos) throws Exception {
        angles(pos,TreeCommit.layout(parents,pos,mask));
        float[] x=lookup();
        for (int i=0;i<22;i++) {
            if (i==1) taps[0]=x;
            int b=4*i;
            float[][] out=pairs[i%11].run(x,cos,sin,mask,cache.read(b,pos),cache.read(b+1,pos),
                    cache.read(b+2,pos),cache.read(b+3,pos));
            if (i==5) taps[1]=out[5];
            if (i==11) taps[2]=out[5];
            if (i==16) taps[3]=out[5];
            if (i==20) taps[4]=out[5];
            System.arraycopy(out,1,pending,b,4);
            x=out[0];
            if (i%11==10) for (int t=0;t<8;t++) {
                float[] row=Arrays.copyOfRange(x,t*3072,(t+1)*3072);
                embeddings.normalize(row);
                System.arraycopy(row,0,x,t*3072,3072);
            }
        }
        return x;
    }

    int[] project(float[] x) throws Exception {
        float[] best=new float[8];
        Arrays.fill(best,Float.NEGATIVE_INFINITY);
        int[] ids=new int[8];
        for (int i=0;i<11;i++) {
            int width=Math.min(16384,166144-i*16384);
            float[] y=heads[i].run(x)[0];
            if (y.length!=8*width) throw new AssertionError("head width");
            for (int row=0;row<8;row++) for (int j=0;j<width;j++) {
                float value=y[row*width+j];
                if (!Float.isFinite(value)) throw new ArithmeticException("target logits");
                if (value>best[row]) {
                    best[row]=value;
                    ids[row]=i*16384+j;
                }
            }
        }
        return ids;
    }

    void commit(int pos,int[] path,boolean updateDraft) throws Exception {
        cache.commit(pending,path,pos);
        if (!updateDraft) return;
        long start=System.nanoTime();
        for (int row=0;row<8;row++) {
            int src=path[Math.min(row,path.length-1)]*3072;
            for (int tap=0;tap<5;tap++) {
                int base=row*15360+tap*3072;
                for (int j=0;j<3072;j++) packed[base+j]=taps[tap][src+j]/32;
            }
        }
        angles(pos,null);
        float[][] kv=prefix.run(packed,cos,sin);
        int[] contiguous=new int[path.length];
        for (int j=0;j<path.length;j++) contiguous[j]=j;
        for (int j=0;j<10;j++) TreeCommit.gather(draftCache[j],kv[j],contiguous,pos);
        prefixTime+=System.nanoTime()-start;
    }

    void propose(int pos,int token) throws Exception {
        long start=System.nanoTime();
        tokens[0]=token;
        Arrays.fill(tokens,1,8,166143);
        angles(pos,null);
        Arrays.fill(mask,0f);
        for (int row=0;row<48;row++) Arrays.fill(mask,row*136+pos,row*136+128,-10000f);
        float[] x=lookup();
        for (int j=0;j<5;j++)
            x=draft[j].run(x,cos,sin,mask,draftCache[2*j],draftCache[2*j+1])[0];
        long mid=System.nanoTime();
        draftTime+=mid-start;
        System.arraycopy(x,3072,x,0,7*3072);
        float[] gates=gate.run(x)[0];
        selector.prepare(gates);
        top.resetScores();
        for (int j=0;j<(full?11:5);j++) top.scan(heads[j].run(x)[0],j);
        if (!full) top.scan(heads[11].run(x)[0],11);
        long selected=System.nanoTime();
        headTime+=selected-mid;
        tree.propose(tokens,parents,pos,top,gates,dynamic);
        treeTime+=System.nanoTime()-selected;
    }

    void generate(int[] prompt,int limit,long loadNs,boolean guard) throws Exception {
        if (prompt.length<1 || prompt.length>64 || limit<2 || limit+prompt.length>128)
            throw new IllegalArgumentException("context");
        long start=System.nanoTime();
        int[] output=new int[limit];
        for (int pos=0;pos<prompt.length;pos+=8) {
            int n=Math.min(8,prompt.length-pos);
            for (int row=0;row<8;row++) {
                tokens[row]=prompt[pos+Math.min(row,n-1)];
                parents[row]=row-1;
            }
            float[] x=target(pos);
            int[] path=new int[n];
            for (int j=0;j<n;j++) path[j]=j;
            commit(pos,path,speculative);
            if (pos+n==prompt.length) output[0]=project(x)[n-1];
        }
        prefixTime=0;
        long first=System.nanoTime();
        int used=1;
        boolean active=speculative;
        int proposals=0;
        DraftGuard policy=new DraftGuard();
        while (used<limit && output[used-1]!=166101) {
            int pos=prompt.length+used-1;
            if (guard && used+1==limit) active=false;
            if (active) {
                propose(pos,output[used-1]);
                proposals++;
            }
            else {
                Arrays.fill(tokens,output[used-1]);
                Arrays.fill(parents,0);
                parents[0]=-1;
            }
            long before=System.nanoTime();
            int[] pred=project(target(pos));
            int[] path=active?TreeCommit.path(parents,tokens,pred,limit-used):new int[]{0};
            if (active) selector.observe(path,pred,tokens,parents,top);
            for (int row:path) output[used++]=pred[row];
            if (guard && active) active=policy.keepDraft(path.length);
            boolean more=used<limit && output[used-1]!=166101;
            if (more) commit(pos,path,active && (!guard || used+1<limit));
            verifyTime+=System.nanoTime()-before;
            rounds++;
        }
        long end=System.nanoTime();
        System.err.println("NBJ fused="+fused+" dynamic="+dynamic+" half="+compact+" fit="+flag("NB_FIT")
                +" decisions="+selector.decisions+" covered="+selector.covered+" matched="+selector.matched
                +" full="+full);
        System.err.println("NBJ ids="+Arrays.toString(Arrays.copyOf(output,used)));
        System.err.println("NBJ rounds="+rounds+" proposals="+proposals+" prefixMs="+prefixTime/1e6+" draftMs="+draftTime/1e6+
                " headMs="+headTime/1e6+" treeMs="+treeTime/1e6+" verifyMs="+(verifyTime-prefixTime)/1e6);
        System.err.println("NBJ loadMs="+loadNs/1e6+" ttftMs="+(first-start)/1e6+
                " decode="+(used-1)*1e9/(end-first)+" total="+used*1e9/(end-start));
    }

    public static void main(String[] args) throws Exception {
        String dir=args[0],bits=args[2];
        if (!bits.equals("off") && !bits.matches("[48]{5}")) throw new IllegalArgumentException("bits");
        int[] prompt=new int[args.length-4];
        for (int i=0;i<prompt.length;i++) prompt[i]=Integer.parseInt(args[4+i]);
        for (String name:new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(dir+"/lib"+name+".so");
        CompiledModel.Options options=new CompiledModel.Options(Accelerator.NPU);
        options.setQualcommOptions(new CompiledModel.QualcommOptions(null,null,null,null,null,null,null,
            CompiledModel.QualcommOptions.HtpPerformanceMode.BURST,null,null,null,null,null,null,null,null,null,null));
        long start=System.nanoTime();
        try (Environment env=Environment.create(Collections.singletonMap(Environment.Option.DispatchLibraryDir,dir));
             JointProbe probe=new JointProbe(dir,!bits.equals("off"))) {
            probe.load(env,options,bits);
            probe.generate(prompt,Integer.parseInt(args[3]),System.nanoTime()-start,
                           System.getenv("NB_GUARD")!=null);
        }
    }
}
