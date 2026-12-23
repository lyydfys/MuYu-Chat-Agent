import com.google.ai.edge.litert.*;
import java.util.*;

/** Isolated draft block timing with fixed prefix K/V. No target verification. */
public final class DraftBlockProbe implements AutoCloseable {
    private final List<DecoderProbe> layers=new ArrayList<>();

    public void close() {
        for (DecoderProbe layer:layers) layer.close();
    }

    static float[][] inputs(String path,int count) throws Exception {
        int pos=(int)DecoderProbe.read(path+"pos")[0];
        if (pos<1 || pos>128) throw new IllegalArgumentException("prefix");
        float[][] data=new float[4+2*count][];
        data[0]=DecoderProbe.read(path+"input");
        data[1]=new float[1024];
        data[2]=new float[1024];
        data[3]=new float[48*136];
        for (int t=0;t<8;t++) for (int j=0;j<128;j++) {
            double a=(pos+t)*Math.pow(120000000.,-(j%64)/64.);
            data[1][t*128+j]=(float)Math.cos(a);
            data[2][t*128+j]=(float)Math.sin(a);
        }
        // All eight local draft positions can attend to one another.
        for (int row=0;row<48;row++) Arrays.fill(data[3],136*row+pos,136*row+128,-10000f);
        for (int i=0;i<count;i++) {
            data[4+2*i]=DecoderProbe.read(path+"k"+i);
            data[5+2*i]=DecoderProbe.read(path+"v"+i);
        }
        return data;
    }

    float[] forward(float[][] data,String path) throws Exception {
        float[] x=data[0];
        for (int i=0;i<layers.size();i++) {
            x=layers.get(i).run(x,data[1],data[2],data[3],data[4+2*i],data[5+2*i])[0];
            if (path!=null) {
                float[] ref=DecoderProbe.read(path+"h"+i);
                if (i<4) for (int j=0;j<ref.length;j++) ref[j]/=32;
                double err=DecoderProbe.diff(x,ref);
                double dot=0,xx=0,yy=0;
                for (int k=3072;k<x.length;k++) {
                    dot+=x[k]*ref[k];
                    xx+=x[k]*x[k];
                    yy+=ref[k]*ref[k];
                }
                double cosine=dot/Math.sqrt(xx*yy);
                if (!Double.isFinite(err) || !Double.isFinite(cosine)) throw new AssertionError("nonfinite");
                System.err.println("NBD layer="+i+" l2="+err+" cosine="+cosine);
            }
        }
        return x;
    }

    void measure(String dir,String name) throws Exception {
        String path=dir+"/df20/"+name+".";
        float[][] data=inputs(path,layers.size());
        System.err.println("NBD sample="+name);
        float[] result=forward(data,path);
        if (layers.size()==5) {
            java.nio.ByteBuffer buf=java.nio.ByteBuffer.allocate(result.length*4)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            buf.asFloatBuffer().put(result);
            java.nio.file.Files.write(java.nio.file.Paths.get(path+"phone"),buf.array());
        }
        double[] times=new double[21];
        for (int i=-4;i<21;i++) {
            long start=System.nanoTime();
            forward(data,null);
            if (i>=0) times[i]=(System.nanoTime()-start)/1e6;
        }
        Arrays.sort(times);
        System.err.println("NBD layers="+layers.size()+" medianMs="+times[10]+" p90Ms="+times[18]);
    }

    public static void main(String[] args) throws Exception {
        String dir=args[0];
        int count=Integer.parseInt(args[3]);
        if (count<1 || count>5) throw new IllegalArgumentException("layers");
        String bits=args[2];
        if (bits.length()==1) bits=bits.repeat(count);
        if (bits.length()!=count || !bits.matches("[48]+")) throw new IllegalArgumentException("bits");
        for (String name:new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(dir+"/lib"+name+".so");
        CompiledModel.Options options=new CompiledModel.Options(Accelerator.NPU);
        options.setQualcommOptions(new CompiledModel.QualcommOptions(null,null,null,null,null,null,null,
            CompiledModel.QualcommOptions.HtpPerformanceMode.BURST,null,null,null,null,null,null,null,null,null,null));
        try (Environment env=Environment.create(Collections.singletonMap(Environment.Option.DispatchLibraryDir,dir));
             DraftBlockProbe probe=new DraftBlockProbe()) {
            for (int i=0;i<count;i++) probe.layers.add(new DecoderProbe(env,options,dir+"/df"+bits.charAt(i)+"_"+i+".aot"));
            for (String name:new String[]{"code","story","tags"}) probe.measure(dir,name);
        }
    }
}
