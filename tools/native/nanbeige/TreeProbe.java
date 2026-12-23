import com.google.ai.edge.litert.*;
import java.util.*;

/** Verify a branching attention mask against sequential NPU calls with independent KV. */
public final class TreeProbe {
    static float[] random(Random r,int n) {
        float[] a=new float[n];
        for (int j=0;j<n;j++) a[j]=(float)r.nextGaussian()*0.05f;
        return a;
    }

    static double median(DecoderProbe model,float[]... inputs) throws Exception {
        double[] times=new double[21];
        for (int i=-5;i<times.length;i++) {
            long start=System.nanoTime();
            if (inputs.length==0) model.replayBuffers();
            else model.run(inputs);
            if (i>=0) times[i]=(System.nanoTime()-start)/1e6;
        }
        Arrays.sort(times);
        return times[10];
    }

    static void verify(DecoderProbe one,DecoderProbe batch,DecoderProbe head,int n,int pos) throws Exception {
        Random rng=new Random(135+pos);
        int[] parents=new int[n];
        parents[0]=-1;
        for (int j=1;j<n;j++) parents[j]=(j-1)/2;
        float[] mask=new float[6*n*(128+n)];
        int[] depth=TreeCommit.layout(parents,pos,mask);
        float[] x=random(rng,n*3072),c=new float[n*128],s=new float[n*128];
        for (int t=0;t<n;t++) for (int j=0;j<128;j++) {
            double angle=(pos+depth[t])*Math.pow(120000000.,-(j%64)/64.);
            c[t*128+j]=(float)Math.cos(angle);
            s[t*128+j]=(float)Math.sin(angle);
        }
        float[][] args={x,c,s,mask,null,null,null,null};
        for (int i=4;i<8;i++) args[i]=random(rng,8*128*128);
        float[][] y=batch.run(args);
        float[][][] refs=new float[n][][];
        double max=0;
        float[][] kv=new float[4][8*127*128];
        for (int t=0;t<n;t++) {
            for (int k=0;k<4;k++) for (int h=0;h<8;h++) {
                int offset=h*127*128;
                System.arraycopy(args[k+4],h*128*128,kv[k],offset,pos*128);
                for (int a=parents[t];a>=0;a=parents[a])
                    System.arraycopy(refs[a][k+1],h*128,kv[k],offset+(pos+depth[a])*128,128);
            }
            float[] bias=new float[128];
            Arrays.fill(bias,pos+depth[t],127,-10000f);
            refs[t]=one.run(Arrays.copyOfRange(x,t*3072,(t+1)*3072),
                Arrays.copyOfRange(c,t*128,(t+1)*128),Arrays.copyOfRange(s,t*128,(t+1)*128),
                bias,kv[0],kv[1],kv[2],kv[3]);
            for (int k=0;k<5;k++) {
                float[] row=new float[refs[t][k].length];
                if (k==0) System.arraycopy(y[k],t*3072,row,0,3072);
                else for (int h=0;h<8;h++) System.arraycopy(y[k],(h*n+t)*128,row,h*128,128);
                max=Math.max(max,DecoderProbe.diff(row,refs[t][k]));
            }
        }
        System.err.println("NBT n="+n+" pos="+pos+" maxL2="+max);
        if (!(max<0.02)) throw new AssertionError("branch mismatch");
        if (pos==41) System.err.println("NBT n="+n+" pairMs="+median(batch,args)+
            " pairDeviceMs="+median(batch)+" headMs="+median(head,x)+" headDeviceMs="+median(head));
    }

    public static void main(String[] args) throws Exception {
        String dir=args[0];
        for (String name:new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(dir+"/lib"+name+".so");
        CompiledModel.Options options=new CompiledModel.Options(Accelerator.NPU);
        options.setQualcommOptions(new CompiledModel.QualcommOptions(null,null,null,null,null,null,null,
            CompiledModel.QualcommOptions.HtpPerformanceMode.BURST,null,null,null,null,null,null,null,null,null,null));
        try (Environment env=Environment.create(Collections.singletonMap(Environment.Option.DispatchLibraryDir,dir));
             DecoderProbe one=new DecoderProbe(env,options,dir+"/b1_0.aot")) {
            for (int n:new int[]{8,16}) try (
                DecoderProbe batch=new DecoderProbe(env,options,dir+"/b"+n+"_0.aot");
                DecoderProbe head=new DecoderProbe(env,options,dir+"/tree"+n+"_0.aot")) {
                for (int pos:new int[]{0,41,123}) verify(one,batch,head,n,pos);
            }
        }
    }
}
