import java.nio.file.*;
import java.util.Arrays;

public final class ZhProbeTest {
    public static void main(String[] args) throws Exception {
        assert DraftTree.width(0.95)==1 && DraftTree.width(0.66)==2;
        assert DraftTree.width(0.4)==4 && DraftTree.width(0.1)==7;
        Path dir=Files.createTempDirectory("selector");
        try {
            Files.write(dir.resolve("selector.bin"),new byte[1028]);
            try (SelectorFit ignored=new SelectorFit(dir.toString(),false,true)) {
                throw new AssertionError("bad magic");
            } catch (java.io.IOException expected) {
                assert expected.getMessage().equals("selector format");
            }
        } finally {
            Files.deleteIfExists(dir.resolve("selector.bin"));
            Files.delete(dir);
        }
        for (int mode=0;mode<=args.length;mode++) {
            TargetKV kv=new TargetKV(mode==0?"":args[0],mode!=0);
            float[][] rows=new float[88][8192];
            for (int i=0;i<88;i++) for (int j=0;j<8192;j++)
                rows[i][j]=(j%1024-i)*0.125f;
            int[] path={0,2,5,7};
            for (int pos=0;pos<128;pos+=4) kv.commit(rows,path,pos);
            for (int i=0;i<88;i++) {
                float[] values=kv.read(i,128);
                for (int h=0;h<8;h++) for (int j=0;j<128;j++) for (int k=0;k<128;k++)
                    if (values[h*16384+j*128+k]!=rows[i][h*1024+path[j%4]*128+k])
                        throw new AssertionError("KV mismatch");
            }
            try {
                kv.read(0,127);
                throw new AssertionError("stale prefix");
            } catch (IllegalStateException expected) {
                assert expected.getMessage().contains("sync");
            }
        }
        System.out.println("KV and selector checks passed, compact="+(args.length>0));
    }
}
