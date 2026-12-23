import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.util.*;

final class DraftTree {
    private final FloatBuffer before,after;
    private final float[] scores=new float[16];
    private final float[] weighted=new float[256];
    private final PriorityQueue<Edge> queue=new PriorityQueue<>();

    static final class Edge implements Comparable<Edge> {
        final int parent,token,depth;
        final double cost;
        Edge(int parent,int token,int depth,double cost) {
            this.parent=parent;
            this.token=token;
            this.depth=depth;
            this.cost=cost;
        }
        public int compareTo(Edge e) {
            int cmp=Double.compare(cost,e.cost);
            if (cmp!=0) return cmp;
            if (parent!=e.parent) return Integer.compare(parent,e.parent);
            return Integer.compare(token,e.token);
        }
    }

    static FloatBuffer map(String file) throws Exception {
        try (RandomAccessFile f=new RandomAccessFile(file,"r")) {
            if (f.length()!=166144L*256*4) throw new IOException("selector size");
            return f.getChannel().map(FileChannel.MapMode.READ_ONLY,0,f.length())
                    .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        }
    }

    DraftTree(String dir) throws Exception {
        before=map(dir+"/predecessor.f32");
        after=map(dir+"/successor.f32");
    }

    static int width(double peak) {
        if (!(peak>=0 && peak<=1)) throw new IllegalArgumentException("peak");
        return peak>=0.92?1:peak>=0.65?2:peak>=0.35?4:7;
    }

    void expand(int parent,int previous,int depth,double cost,DraftHeadProbe head,float[] gate,boolean dynamic) {
        for (int j=0;j<256;j++) weighted[j]=before.get(previous*256+j)*gate[depth*256+j];
        float max=Float.NEGATIVE_INFINITY;
        for (int i=0;i<16;i++) {
            int base=head.token(depth,i)*256;
            float score=head.score(depth,i);
            for (int j=0;j<256;j++) score+=weighted[j]*after.get(base+j);
            if (!Float.isFinite(score)) throw new ArithmeticException("selector");
            scores[i]=score;
            max=Math.max(max,score);
        }
        double sum=0;
        for (float s:scores) sum+=Math.exp(s-max);
        double z=Math.log(sum)+max;
        int limit=dynamic?width(Math.exp(max-z)):16;
        for (int i=0;i<16;i++) {
            double penalty=0;
            if (dynamic) {
                int rank=0;
                for (int j=0;j<16;j++)
                    if (scores[j]>scores[i] || (scores[j]==scores[i] && j<i)) rank++;
                // Keep reserve edges for EOS and near-context exhaustion.
                if (rank>=limit) penalty=32;
            }
            queue.add(new Edge(parent,head.token(depth,i),depth+1,cost+z-scores[i]+penalty));
        }
    }

    void propose(int[] tokens,int[] parents,int pos,DraftHeadProbe head,float[] gate,boolean dynamic) {
        queue.clear();
        parents[0]=-1;
        if (pos==127) {
            Arrays.fill(tokens,1,8,tokens[0]);
            Arrays.fill(parents,1,8,0);
            return;
        }
        expand(0,tokens[0],0,0,head,gate,dynamic);
        for (int row=1;row<8;row++) {
            Edge e=queue.remove();
            tokens[row]=e.token;
            parents[row]=e.parent;
            if (row<7 && e.depth<7 && pos+e.depth<127 && e.token!=166101)
                expand(row,e.token,e.depth,e.cost,head,gate,dynamic);
        }
    }
}
