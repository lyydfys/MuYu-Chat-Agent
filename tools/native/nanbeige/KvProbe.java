import com.google.ai.edge.litert.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

public class KvProbe {
    private static float[] floats(String path) throws Exception {
        byte[] bytes = Files.readAllBytes(Paths.get(path));
        FloatBuffer data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        float[] result = new float[data.remaining()];
        data.get(result);
        return result;
    }
    public static void main(String[] args) throws Exception {
        if (args.length < 4) throw new IllegalArgumentException();
        String lib = args[0];
        if (!args[1].matches("V[0-9]+")) throw new IllegalArgumentException();
        CompiledModel.Options options = new CompiledModel.Options(Accelerator.NPU);
        options.setQualcommOptions(new CompiledModel.QualcommOptions(
                null, null, null, null, null, null, null,
                CompiledModel.QualcommOptions.HtpPerformanceMode.valueOf(args[2]),
                null, null, null, null, null, null, null, null, null, null));
        for (String name : new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(lib + "/lib" + name + ".so");
        try (Environment env = Environment.create(Collections.singletonMap(
                Environment.Option.DispatchLibraryDir, lib))) {
            for (String file : Arrays.copyOfRange(args, 3, args.length)) {
                float[] input = floats(file + ".input");
                float[] ref = floats(file + ".ref");
                if (input.length == 0 || ref.length == 0 || ref.length % 1024 != 0)
                    throw new AssertionError("invalid probe dimensions");
                try (CompiledModel model = CompiledModel.create(file + ".aot",
                        options, env)) {
                    if (!model.isNonCpuFullyAccelerated()) throw new AssertionError("CPU fallback");
                    try (TensorBuffer x = model.createInputBuffers(0).get(0);
                         TensorBuffer y = model.createOutputBuffers(0).get(0)) {
                        double[] times = new double[30];
                        double worst = 0;
                        for (int i = -4; i < times.length; i++) {
                            long start = System.nanoTime();
                            x.writeFloat(input);
                            model.run(Collections.singletonList(x), Collections.singletonList(y), 0);
                            float[] out = y.readFloat();
                            if (i >= 0) times[i] = (System.nanoTime() - start) / 1e6;
                            if (ref.length != out.length) throw new AssertionError("shape");
                            for (int part = 0; part < out.length; part += 1024) {
                                double err = 0, mag = 0;
                                for (int k = part; k < part + 1024; k++) {
                                    double diff = out[k] - ref[k];
                                    err += diff * diff;
                                    mag += ref[k] * ref[k];
                                }
                                worst = Math.max(worst, Math.sqrt(err / mag));
                            }
                        }
                        Arrays.sort(times);
                        System.out.println(file + " NONCPU=true relativeL2=" + worst
                                + " medianMs=" + (times[14]+times[15])/2 + " p90Ms=" + times[26]);
                        if (!(worst < 0.02)) throw new AssertionError("numeric error");
                    }
                }
            }
        }
    }
}


