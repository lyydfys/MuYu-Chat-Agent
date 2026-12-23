/** Per-request target banks. Reuse four graph inputs across both passes. */
final class TargetKV {
    private static final int SIZE=8*128*128;
    private final float[][] inputs;
    private final short[][] half;
    private int length;

    TargetKV(String dir,boolean compact) {
        if (compact) System.load(dir+"/libnbhalf.so");
        inputs=new float[compact?4:88][SIZE];
        half=compact?new short[88][SIZE]:null;
    }

    private static native void unpack(short[] packed,float[] dst,int length);
    private static native boolean pack(float[] pending,short[] packed,int pos,int[] path);

    float[] read(int bank,int pos) {
        if (pos!=length) throw new IllegalStateException("KV prefix out of sync");
        if (half==null) return inputs[bank];
        float[] dst=inputs[bank%4];
        if (pos!=0) unpack(half[bank],dst,pos);
        return dst;
    }

    void commit(float[][] pending,int[] path,int pos) {
        if (length!=pos || path.length==0 || pos+path.length>128 || path[0]!=0)
            throw new IllegalArgumentException("KV interval");
        for (int j=0;j<path.length;j++)
            if (path[j]>=8 || (j>0 && path[j]<=path[j-1]))
                throw new IllegalArgumentException("KV path");
        for (int i=0;i<88;i++) {
            if (pending[i].length!=8*8*128) throw new IllegalArgumentException("KV shape");
            if (half==null) TreeCommit.gather(inputs[i],pending[i],path,pos);
            else if (!pack(pending[i],half[i],pos,path))
                throw new ArithmeticException("non-representable half KV");
        }
        length+=path.length;
    }
}
