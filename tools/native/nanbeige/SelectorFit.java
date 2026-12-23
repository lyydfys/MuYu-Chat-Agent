import java.io.*;
import java.nio.file.*;

/** Optional diagonal adapter for the 256-dimensional draft transition score.
 * Teacher labels must come from the accepted ancestry only, including the first miss.
 */
final class SelectorFit implements Closeable {
    private static final int MAGIC=0x4e425331;
    private final DataOutputStream trace;
    private final float[] scales;
    private float[] gates;
    int decisions,covered,matched;

    SelectorFit(String dir,boolean collect,boolean adapt) throws IOException {
        if (collect && adapt) throw new IllegalArgumentException("train or apply");
        if (adapt) {
            scales=new float[256];
            try (DataInputStream in=new DataInputStream(new FileInputStream(dir+"/selector.bin"))) {
                if (in.readInt()!=MAGIC) throw new IOException("selector format");
                for (int j=0;j<256;j++) {
                    float v=in.readFloat();
                    if (!(v>=0.5f && v<=1.5f)) throw new IOException("selector value");
                    scales[j]=v;
                }
                if (in.read()!=-1) throw new IOException("selector length");
            }
        } else scales=null;
        trace=collect?new DataOutputStream(new BufferedOutputStream(
                Files.newOutputStream(Paths.get(dir,"train.trace"),StandardOpenOption.CREATE_NEW))):null;
    }

    void prepare(float[] values) {
        if (values.length!=8*256) throw new IllegalArgumentException("gate shape");
        if (scales!=null) for (int i=0;i<7*256;i++) values[i]*=scales[i%256];
        gates=values;
    }

    void observe(int[] path,int[] pred,int[] tokens,int[] parents,DraftHeadProbe top) throws IOException {
        for (int d=0;d<Math.min(7,path.length);d++) {
            int row=path[d],label=pred[row],rank=-1;
            for (int k=0;k<16;k++) if (top.token(d,k)==label) rank=k;
            decisions++;
            if (rank>=0) covered++;
            for (int i=1;i<8;i++) if (parents[i]==row && tokens[i]==label) {
                matched++;
                break;
            }
            if (trace==null) continue;
            trace.writeInt(d);
            trace.writeInt(tokens[row]);
            trace.writeInt(rank);
            for (int k=0;k<16;k++) trace.writeInt(top.token(d,k));
            for (int k=0;k<16;k++) trace.writeFloat(top.score(d,k));
            for (int j=0;j<256;j++) trace.writeFloat(gates[d*256+j]);
        }
    }

    public void close() throws IOException {
        if (trace!=null) trace.close();
    }
}
