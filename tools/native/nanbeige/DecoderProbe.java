import com.google.ai.edge.litert.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

public final class DecoderProbe implements AutoCloseable {
    private final CompiledModel model;
    private final List<TensorBuffer> in = new ArrayList<>();
    private final List<TensorBuffer> out = new ArrayList<>();

    DecoderProbe(Environment env, CompiledModel.Options options, String path) throws Exception {
        model = CompiledModel.create(path, options, env);
        try {
            if (!model.isNonCpuFullyAccelerated()) throw new AssertionError("CPU fallback " + path);
            in.addAll(model.createInputBuffers(0));
            out.addAll(model.createOutputBuffers(0));
        } catch (Throwable t) {
            close();
            throw t;
        }
    }

    public void close() {
        for (TensorBuffer t : in) t.close();
        for (TensorBuffer t : out) t.close();
        model.close();
    }

    static float[] read(String path) throws Exception {
        byte[] bytes = Files.readAllBytes(Paths.get(path));
        float[] a = new float[bytes.length/4];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(a);
        return a;
    }

    static double diff(float[] actual, float[] ref) {
        if (actual.length != ref.length || ref.length == 0) throw new AssertionError("shape");
        double sum = 0, total = 0;
        for (int i=0; i<ref.length; i++) {
            double error = actual[i] - ref[i];
            sum += error*error;
            total += ref[i]*ref[i];
        }
        return Math.sqrt(sum/total);
    }

    float[][] run(float[]... data) throws Exception {
        if (data.length!=in.size()) throw new IllegalArgumentException("input count");
        for (int i=0; i<in.size(); i++) in.get(i).writeFloat(data[i]);
        model.run(in,out,0);
        float[][] result = new float[out.size()][];
        for (int j=0; j<out.size(); ++j) result[j]=out.get(j).readFloat();
        return result;
    }

    // Profiling only, immediately after run() with identical buffer contents.
    // This omits host I/O and cannot advance autoregressive state.
    void replayBuffers() throws Exception {
        model.run(in,out,0);
    }

    void check(String prefix) throws Exception {
        if (in.size()!=6 || out.size()!=3) throw new AssertionError("unexpected graph IO");
        float[][] inputs = new float[6][];
        for (int i=0; i<6; ++i) inputs[i] = read(prefix + ".in" + i);
        double[] times = new double[20];
        for (int run=-4; run<20; run++) {
            long start = System.nanoTime();
            for (int i=0; i<6; i++) in.get(i).writeFloat(inputs[i]);
            model.run(in,out,0);
            float[][] result = new float[3][];
            for (int j=0; j<3; ++j) result[j] = out.get(j).readFloat();
            if (run>=0) times[run] = (System.nanoTime()-start)/1e6;
            if (run==19) {
                for (int j=0; j<3; ++j) {
                    double error = diff(result[j],read(prefix+".out"+j));
                    System.err.println("NBG layer " + prefix + " output=" + j + " L2=" + error);
                    if (!(error<0.02)) throw new AssertionError("layer output");
                }
            }
        }
        Arrays.sort(times);
        System.err.println("NBG NONCPU=true median="+(times[9]+times[10])/2+" p90="+times[17]);
    }

    public static void main(String[] args) throws Exception {
        String dir = args[0];
        for (String name : new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(dir+"/lib"+name+".so");
        CompiledModel.Options options = new CompiledModel.Options(Accelerator.NPU);
        options.setQualcommOptions(new CompiledModel.QualcommOptions(
            null,null,null,null,null,null,null,CompiledModel.QualcommOptions.HtpPerformanceMode.valueOf(args[2]),
            null,null,null,null,null,null,null,null,null,null));
        try (Environment env = Environment.create(Collections.singletonMap(
                Environment.Option.DispatchLibraryDir, dir));
             DecoderProbe probe = new DecoderProbe(env,options,dir+"/layer0.aot")) {
            for (int pos : new int[]{0,7,127}) probe.check(dir+"/pos"+pos);
        }
    }
}

