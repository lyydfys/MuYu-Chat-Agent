import com.google.ai.edge.litert.*;
import java.util.*;

/** Check all four causal rows against the corresponding sequential pair. */
public final class VerifyPair {
    private static final int H=128;
    private static float[] samples(Random rng, int n) {
        float[] data=new float[n];
        for (int i=0;i<n;i++) data[i]=(float)rng.nextGaussian()*0.05f;
        return data;
    }

    static void check(DecoderProbe one, DecoderProbe four, int pos) throws Exception {
        Random rng=new Random(101+pos);
        float[] x=samples(rng,4*3072), c=new float[512], s=new float[512], bias=new float[24*128];
        for (int t=0;t<4;t++) for (int j=0;j<H;j++) {
            double r=(pos+t)*Math.pow(120000000.,-(j%64)/64.);
            c[t*H+j]=(float)Math.cos(r);
            s[t*H+j]=(float)Math.sin(r);
        }
        LookupDraft.mask(bias,pos);
        float[][] a=new float[4][], b=new float[4][8*127*H];
        for (int j=0;j<4;j++) {
            a[j]=samples(rng,8*124*H);
            for (int h=0;h<8;h++) System.arraycopy(a[j],h*124*H,b[j],h*127*H,pos*H);
        }
        float[][] batch=four.run(x,c,s,bias,a[0],a[1],a[2],a[3]);
        double max=0;
        for (int t=0;t<4;t++) {
            float[] mask=new float[128];
            Arrays.fill(mask,pos+t,127,-10000);
            float[][] seq=one.run(Arrays.copyOfRange(x,3072*t,3072*(t+1)),
                Arrays.copyOfRange(c,t*H,(t+1)*H),Arrays.copyOfRange(s,t*H,(t+1)*H),
                mask,b[0],b[1],b[2],b[3]);
            for (int j=0;j<5;j++) {
                float[] actual=new float[seq[j].length];
                if (j==0) System.arraycopy(batch[j],t*3072,actual,0,3072);
                else for (int h=0;h<8;h++) {
                    System.arraycopy(batch[j],(h*4+t)*H,actual,h*H,H);
                    if (pos+t<127) System.arraycopy(seq[j],h*H,b[j-1],(h*127+pos+t)*H,H);
                }
                max=Math.max(max,DecoderProbe.diff(actual,seq[j]));
            }
        }
        System.err.println("NBH check pos="+pos+" maxRelativeL2="+max);
        if (!(max<0.02)) throw new AssertionError("verification rows");
    }

    public static void main(String[] args) throws Exception {
        String dir=args[0];
        for (String name:new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(dir+"/lib"+name+".so");
        CompiledModel.Options options=new CompiledModel.Options(Accelerator.NPU);
        options.setQualcommOptions(new CompiledModel.QualcommOptions(null,null,null,null,null,null,null,
            CompiledModel.QualcommOptions.HtpPerformanceMode.BURST,null,null,null,null,null,null,null,null,null,null));
        try (Environment env=Environment.create(Collections.singletonMap(Environment.Option.DispatchLibraryDir,dir));
             DecoderProbe one=new DecoderProbe(env,options,dir+"/b1_0.aot");
             DecoderProbe four=new DecoderProbe(env,options,dir+"/b4_0.aot")) {
            for (int pos:new int[]{0,1,41,123,124}) check(one,four,pos);
        }
    }
}
