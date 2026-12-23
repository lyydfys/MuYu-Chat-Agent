import java.util.Arrays;

/** Propose only from already committed tokens. Never consult reference outputs. */
final class LookupDraft {
    // Single decimal token IDs from the pinned Nanbeige tokenizer.
    private static final int[] DIGITS={152368,152367,152375,152385,152395,152394,152408,152413,152411,152398};

    private static int digit(int token) {
        for (int i=0;i<DIGITS.length;i++) if (DIGITS[i]==token) return i;
        return -1;
    }

    // Extrapolate repeated records with one changing numeric field.
    // Compare two periods, then use the last period as the continuation.
    static int periodic(int[] history, int size, int[] block) {
        for (int width=3;width<=Math.min(32,size/2);width++) {
            int changed=-1, replacement=-1;
            boolean valid=true;
            for (int i=0;i<width;i++) {
                int current=history[size-width+i], old=history[size-2*width+i];
                if (current==old) continue;
                int a=digit(old), b=digit(current), next=b+(b-a);
                if (changed>=0 || a<0 || b<0 || next<0 || next>=10) {
                    valid=false;
                    break;
                }
                changed=i;
                replacement=DIGITS[next];
            }
            if (!valid) continue;
            System.arraycopy(history,size-width,block,1,3);
            if (changed>=0 && changed<3) block[changed+1]=replacement;
            return 3;
        }
        return 0;
    }

    static int propose(int[] history, int size, int[] block) {
        if (size<1 || size>history.length || block.length!=4) throw new IllegalArgumentException();
        Arrays.fill(block, history[size-1]);
        if (periodic(history,size,block)>0) return 3;
        for (int len=Math.min(size-1,16);len>=2;len--) {
            for (int end=size-1;end>=len;end--) {
                if (!Arrays.equals(history,end-len,end,history,size-len,size)) continue;
                int take=Math.min(3,size-end);
                System.arraycopy(history,end,block,1,take);
                return take;
            }
        }
        return 0;
    }

    // One current token and each matching candidate become valid KV rows.
    // The last emitted prediction remains the next unprocessed input.
    static int commit(int[] block, int proposals, int[] predictions, int remaining) {
        if (proposals<0 || proposals>3 || remaining<1) throw new IllegalArgumentException();
        int rows=1;
        while (rows<=proposals && rows<remaining && predictions[rows-1]!=166101 &&
                predictions[rows-1]==block[rows]) rows++;
        return rows;
    }

    static void mask(float[] dst,int pos) {
        if (pos<0 || pos>124 || dst.length!=24*128) throw new IllegalArgumentException();
        Arrays.fill(dst,-10000f);
        for (int r=0;r<24;r++) {
            int base=r*128;
            Arrays.fill(dst,base,base+pos,0f);
            Arrays.fill(dst,base+124,base+125+r/6,0f);
        }
    }
}
