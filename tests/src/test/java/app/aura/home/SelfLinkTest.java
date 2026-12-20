package app.aura.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** What goes round SelfLink: only TCP between its two addresses, turned about with its checksums still right. */
public class SelfLinkTest {
    private static final int[] TV = {10, 99, 0, 1}, MADE_UP = {10, 99, 0, 2};

    @Test
    public void turnsAPacketAboutAndLeavesItValid() {
        byte[] p = packet(TV, MADE_UP, 6);
        byte[] was = p.clone();
        assertTrue(SelfLink.turn(p, p.length));
        assertArrayEquals(packet(MADE_UP, TV, 6), p);
        assertEquals("the IP header's checksum", 0, sum(p, 0, 20, 0));
        assertEquals("TCP's, which covers the addresses too", 0, sum(p, 20, p.length - 20, pseudo(p)));
        // ports and data are as they were
        for (int i = 20; i < p.length; i++) assertEquals(was[i], p[i]);
    }

    @Test
    public void letsNothingElseThrough() {
        assertFalse("another address", SelfLink.turn(packet(TV, new int[]{8, 8, 8, 8}, 6), 44));
        assertFalse("from elsewhere", SelfLink.turn(packet(new int[]{192, 168, 1, 5}, MADE_UP, 6), 44));
        assertFalse("not TCP", SelfLink.turn(packet(TV, MADE_UP, 17), 44));
        byte[] six = packet(TV, MADE_UP, 6);
        six[0] = 0x60;
        assertFalse("IPv6", SelfLink.turn(six, six.length));
        assertFalse("cut short", SelfLink.turn(packet(TV, MADE_UP, 6), 30));
    }

    private static byte[] packet(int[] from, int[] to, int protocol) {
        byte[] p = new byte[44];
        p[0] = 0x45;
        p[3] = 44;
        p[8] = 64;
        p[9] = (byte) protocol;
        for (int i = 0; i < 4; i++) {
            p[12 + i] = (byte) from[i];
            p[16 + i] = (byte) to[i];
        }
        put(p, 10, sum(p, 0, 20, 0));
        put(p, 20, 40123);
        put(p, 22, 5555);
        p[32] = 0x50;
        p[33] = 0x18;
        p[40] = 'C';
        p[41] = 'N';
        p[42] = 'X';
        p[43] = 'N';
        put(p, 36, sum(p, 20, 24, pseudo(p)));
        return p;
    }

    private static int pseudo(byte[] p) {
        int s = 6 + p.length - 20;
        for (int i = 12; i < 20; i += 2) s += (p[i] & 0xFF) << 8 | p[i + 1] & 0xFF;
        return s;
    }

    private static int sum(byte[] p, int at, int n, int start) {
        int s = start;
        for (int i = at; i < at + n; i += 2) s += (p[i] & 0xFF) << 8 | p[i + 1] & 0xFF;
        while (s >> 16 != 0) s = (s & 0xFFFF) + (s >> 16);
        return ~s & 0xFFFF;
    }

    private static void put(byte[] p, int at, int v) {
        p[at] = (byte) (v >> 8);
        p[at + 1] = (byte) v;
    }
}
