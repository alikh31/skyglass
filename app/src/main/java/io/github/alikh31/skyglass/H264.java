package io.github.alikh31.skyglass;

/** Just enough H.264 parsing to learn the picture size from the sequence parameter set of an Annex B stream. */
final class H264 {
    private H264() {}

    /** {width, height} from the first SPS in the access unit, or null if there is none. */
    static int[] size(byte[] au) {
        for (int i = 0; i + 4 < au.length; i++) {
            if (au[i] != 0 || au[i + 1] != 0) continue;
            int start = au[i + 2] == 1 ? i + 3 : (au[i + 2] == 0 && au[i + 3] == 1 ? i + 4 : -1);
            if (start < 0 || start >= au.length) continue;
            if ((au[start] & 0x1f) == 7) {
                int end = au.length;
                for (int k = start + 1; k + 2 < au.length; k++)
                    if (au[k] == 0 && au[k + 1] == 0 && (au[k + 2] == 1 || (au[k + 2] == 0 && k + 3 < au.length && au[k + 3] == 1))) { end = k; break; }
                try {
                    return spsSize(au, start + 1, end);
                } catch (RuntimeException e) {
                    return null;
                }
            }
            i = start;
        }
        return null;
    }

    private static int[] spsSize(byte[] b, int from, int to) {
        // Remove emulation prevention bytes (00 00 03).
        byte[] r = new byte[to - from];
        int n = 0;
        for (int i = from; i < to; i++) {
            if (i >= from + 2 && b[i] == 3 && b[i - 1] == 0 && b[i - 2] == 0) continue;
            r[n++] = b[i];
        }
        Bits s = new Bits(r, n);
        int profile = s.u(8);
        s.u(16);
        s.ue();
        int chroma = 1;
        if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44 || profile == 83
                || profile == 86 || profile == 118 || profile == 128 || profile == 138 || profile == 139 || profile == 134) {
            chroma = s.ue();
            if (chroma == 3) s.u(1);
            s.ue();
            s.ue();
            s.u(1);
            if (s.u(1) == 1) throw new IllegalArgumentException("scaling lists not supported");
        }
        s.ue();
        int pocType = s.ue();
        if (pocType == 0) s.ue();
        else if (pocType == 1) {
            s.u(1); s.se(); s.se();
            int cycle = s.ue();
            for (int i = 0; i < cycle; i++) s.se();
        }
        s.ue();
        s.u(1);
        int wMbs = s.ue() + 1, hMap = s.ue() + 1, frameMbsOnly = s.u(1);
        if (frameMbsOnly == 0) s.u(1);
        s.u(1);
        int cl = 0, cr = 0, ct = 0, cb = 0;
        if (s.u(1) == 1) { cl = s.ue(); cr = s.ue(); ct = s.ue(); cb = s.ue(); }
        int subW = chroma == 1 || chroma == 2 ? 2 : 1, subH = chroma == 1 ? 2 : 1;
        int w = wMbs * 16 - (cl + cr) * (chroma == 0 ? 1 : subW);
        int h = (2 - frameMbsOnly) * hMap * 16 - (ct + cb) * (chroma == 0 ? 1 : subH) * (2 - frameMbsOnly);
        return new int[] {w, h};
    }

    private static final class Bits {
        private final byte[] b;
        private final int len;
        private int pos;

        Bits(byte[] b, int len) { this.b = b; this.len = len * 8; }

        int u(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                if (pos >= len) throw new IllegalArgumentException("short SPS");
                v = (v << 1) | ((b[pos >> 3] >> (7 - (pos & 7))) & 1);
                pos++;
            }
            return v;
        }

        int ue() {
            int zeros = 0;
            while (u(1) == 0) if (++zeros > 31) throw new IllegalArgumentException("bad SPS");
            return (1 << zeros) - 1 + (zeros == 0 ? 0 : u(zeros));
        }

        int se() {
            int k = ue();
            return (k & 1) == 1 ? (k + 1) / 2 : -(k / 2);
        }
    }
}
