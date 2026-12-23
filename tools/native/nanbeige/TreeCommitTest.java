import java.util.Arrays;

public final class TreeCommitTest {
    public static void main(String[] args) {
        int[] parents={-1,0,0,1,2,2,4,4};
        int[] tokens={1,2,3,4,5,6,7,8};
        int[] predicted={3,4,5,7,8,9,10,11};
        int[] path=TreeCommit.path(parents,tokens,predicted,20);
        assert Arrays.equals(path,new int[]{0,2,4,7});
        assert Arrays.equals(TreeCommit.path(parents,tokens,predicted,2),new int[]{0,2});
        predicted[2]=166101;
        assert Arrays.equals(TreeCommit.path(parents,tokens,predicted,8),new int[]{0,2});
        float[] mask=new float[8*6*136];
        int[] depth=TreeCommit.layout(parents,124,mask);
        assert depth[7]==3;
        for (int h=0;h<6;h++) for (int i=0;i<136;i++) {
            boolean visible=i<124 || i==128 || i==130 || i==132 || i==135;
            assert (mask[(42+h)*136+i]==0f)==visible;
        }
        float[] cache=new float[8*128*128],pending=new float[8*8*128];
        for (int i=0;i<pending.length;i++) pending[i]=i+1;
        TreeCommit.gather(cache,pending,path,124);
        for (int h=0;h<8;h++) for (int i=0;i<4;i++) for (int j=0;j<128;j++)
            assert cache[(h*128+124+i)*128+j]==pending[(h*8+path[i])*128+j];
        float[] saved=cache.clone();
        try {
            TreeCommit.gather(cache,pending,new int[]{0,2,8},0);
            throw new AssertionError("bad path accepted");
        } catch (IllegalArgumentException expected) {
            assert Arrays.equals(saved,cache);
        }
    }
}
