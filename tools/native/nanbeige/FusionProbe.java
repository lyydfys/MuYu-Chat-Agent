import com.google.ai.edge.litert.*;
import java.util.*;

/** Compare two independent pairs with the same four layers in one NPU graph. */
public final class FusionProbe {
    static float[][] input(int pos) {
        Random rng=new Random(319+pos);
        int[] parents={-1,0,1,0,3,4,1,4};
        float[] mask=new float[48*136];
        int[] depth=TreeCommit.layout(parents,pos,mask);
        float[] c=new float[1024],s=new float[1024];
        for (int t=0;t<8;t++) for (int j=0;j<128;j++) {
            double angle=(pos+depth[t])*Math.pow(120000000.,-(j%64)/64.);
            c[t*128+j]=(float)Math.cos(angle);
            s[t*128+j]=(float)Math.sin(angle);
        }
        float[][] inputs=new float[12][];
        inputs[0]=TreeProbe.random(rng,8*3072);
        inputs[1]=c;
        inputs[2]=s;
        inputs[3]=mask;
        for (int i=4;i<12;i++) inputs[i]=TreeProbe.random(rng,8*128*128);
        return inputs;
    }

    static void compare(DecoderProbe a,DecoderProbe b,DecoderProbe fused,int pos) throws Exception {
        float[][] all=input(pos);
        float[][] first=Arrays.copyOf(all,8);
        float[][] second=first.clone();
        System.arraycopy(all,8,second,4,4);
        float[][] left=a.run(first);
        second[0]=left[0];
        float[][] right=b.run(second);
        float[][] combined=fused.run(all);
        if (left.length!=6 || right.length!=5 || combined.length!=11)
            throw new AssertionError("tap count");
        double hidden=DecoderProbe.diff(combined[0],right[0]);
        double taps=Math.max(DecoderProbe.diff(combined[9],left[5]),DecoderProbe.diff(combined[10],left[0]));
        double kv=0;
        for (int j=1;j<=4;j++) {
            kv=Math.max(kv,DecoderProbe.diff(combined[j],left[j]));
            kv=Math.max(kv,DecoderProbe.diff(combined[j+4],right[j]));
        }
        System.err.println("NBF pos="+pos+" hidden="+hidden+" taps="+taps+" kv="+kv);
        if (!(hidden<0.02 && taps<0.02 && kv<0.02)) throw new AssertionError("fusion mismatch");
        if (pos!=41) return;
        double[][] times=new double[2][31];
        for (int i=-6;i<31;i++) for (int j=0;j<2;j++) {
            int mode=(i+j)&1;
            long start=System.nanoTime();
            if (mode==0) {
                second[0]=a.run(first)[0];
                b.run(second);
            } else fused.run(all);
            if (i>=0) times[mode][i]=(System.nanoTime()-start)/1e6;
        }
        for (double[] t:times) Arrays.sort(t);
        System.err.println("NBF splitMs="+times[0][15]+" fusedMs="+times[1][15]+
            " splitP90="+times[0][27]+" fusedP90="+times[1][27]);
    }

    static void comparePacked(DecoderProbe original,DecoderProbe packed,int pos,String dir) throws Exception {
        float[][] args=Arrays.copyOf(input(Math.max(0,pos)),8);
        if (pos<0) {
            args[0]=DecoderProbe.read(dir+"/prompt"+(-pos)+".f32");
            TreeCommit.layout(new int[]{-1,0,1,2,3,4,5,6},0,args[3]);
            for (int t=0;t<8;t++) for (int j=0;j<128;j++) {
                double angle=t*Math.pow(120000000.,-(j%64)/64.);
                args[1][t*128+j]=(float)Math.cos(angle);
                args[2][t*128+j]=(float)Math.sin(angle);
            }
        }
        float[][] ref=original.run(args), actual=packed.run(args);
        if (ref.length!=6 || actual.length!=6) throw new AssertionError("tap count");
        double max=0;
        double[] errors=new double[6];
        for (int j=0;j<6;j++) {
            errors[j]=DecoderProbe.diff(actual[j],ref[j]);
            max=Math.max(max,errors[j]);
        }
        System.err.println("NBZ pos="+pos+" maxL2="+max+" byOutput="+Arrays.toString(errors));
        if (!(max<0.02)) throw new AssertionError("projection mismatch");
        if (pos!=41) return;
        DecoderProbe[] models={original,packed};
        double[][] times=new double[2][31];
        for (int i=-6;i<31;i++) for (int j=0;j<2;j++) {
            int mode=(i+j)&1;
            long start=System.nanoTime();
            models[mode].run(args);
            if (i>=0) times[mode][i]=(System.nanoTime()-start)/1e6;
        }
        for (double[] t:times) Arrays.sort(t);
        System.err.println("NBZ splitMs="+times[0][15]+" packedMs="+times[1][15]+
            " splitP90="+times[0][27]+" packedP90="+times[1][27]);
    }

    public static void main(String[] args) throws Exception {
        String dir=args[0];
        for (String name:new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(dir+"/lib"+name+".so");
        CompiledModel.Options options=new CompiledModel.Options(Accelerator.NPU);
        options.setQualcommOptions(new CompiledModel.QualcommOptions(null,null,null,null,null,null,null,
            CompiledModel.QualcommOptions.HtpPerformanceMode.BURST,null,null,null,null,null,null,null,null,null,null));
        try (Environment env=Environment.create(Collections.singletonMap(Environment.Option.DispatchLibraryDir,dir));
             DecoderProbe a=new DecoderProbe(env,options,dir+"/tap2_8_0.aot")) {
            if (args.length>2) {
                if (!Arrays.asList("zip","kvp","ffp").contains(args[2]))
                    throw new IllegalArgumentException("projection");
                try (DecoderProbe packed=new DecoderProbe(env,options,dir+"/"+args[2]+"2_8_0.aot")) {
                    for (int pos:new int[]{0,41,124,-1,-2}) comparePacked(a,packed,pos,dir);
                }
            } else try (DecoderProbe b=new DecoderProbe(env,options,dir+"/tap2_8_2.aot");
                        DecoderProbe fused=new DecoderProbe(env,options,dir+"/tap4_8_0.aot")) {
                for (int pos:new int[]{0,41,124}) compare(a,b,fused,pos);
            }
        }
    }
}
