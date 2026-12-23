/** Tree row 0 consumes the pending token. Each other row has one earlier parent. */
final class TreeCommit {
    private static final int EOS=166101;

    static int[] layout(int[] parents,int pos,float[] mask) {
        int n=parents.length, width=128+n;
        if (pos<0 || n<1 || parents[0]!=-1 || mask.length!=6*n*width)
            throw new IllegalArgumentException("layout");
        int[] depth=new int[n];
        java.util.Arrays.fill(mask,-10000f);
        for (int t=0;t<n;t++) {
            if (t>0) {
                if (parents[t]<0 || parents[t]>=t) throw new IllegalArgumentException("parent");
                depth[t]=depth[parents[t]]+1;
            }
            if (pos+depth[t]>=128) throw new IllegalArgumentException("context");
            for (int h=0;h<6;h++) {
                int base=(6*t+h)*width;
                java.util.Arrays.fill(mask,base,base+pos,0f);
                for (int j=t;j>=0;j=parents[j]) mask[base+128+j]=0f;
            }
        }
        return depth;
    }

    static int[] path(int[] parents,int[] tokens,int[] predicted,int remaining) {
        int n=parents.length;
        if (n==0 || tokens.length!=n || predicted.length!=n || remaining<1 || parents[0]!=-1)
            throw new IllegalArgumentException("tree dimensions");
        int[] rows=new int[Math.min(n,remaining)];
        int used=1;
        for (int i=1;i<n && used<rows.length;i++) {
            int last=rows[used-1];
            if (predicted[last]==EOS) break;
            if (parents[i]==last && tokens[i]==predicted[last]) rows[used++]=i;
        }
        return java.util.Arrays.copyOf(rows,used);
    }

    // Destination is the 128-slot cache of a single K or V tensor, head-major.
    static void gather(float[] cache,float[] pending,int[] rows,int pos) {
        int width=pending.length/(8*128);
        if (cache.length!=8*128*128 || width*8*128!=pending.length || pos<0 ||
            pos>=128 || rows.length<1 || rows.length>128-pos || rows[0]!=0)
            throw new IllegalArgumentException("invalid cache interval");
        for (int i=0;i<rows.length;i++)
            if (rows[i]>=width || (i>0 && rows[i]<=rows[i-1]))
                throw new IllegalArgumentException("invalid row");
        for (int h=0;h<8;h++) for (int i=0;i<rows.length;i++)
            System.arraycopy(pending,(h*width+rows[i])*128,cache,(h*128+pos+i)*128,128);
    }
}
