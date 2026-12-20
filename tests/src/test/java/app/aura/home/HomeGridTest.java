package app.aura.home;

import org.junit.Test;
import java.util.Random;
import static org.junit.Assert.*;

public class HomeGridTest {
    @Test public void wideKeepsTheEntryColumnAndTallKeepsTheEntryRow() {
        // 0 1 2 3 4
        // 5 5 6 6 7
        // 5 5 8 9 A
        HomeGrid g = new HomeGrid(5, new int[]{1,1,1,1,1,4,2,1,1,1,1});
        assertEquals(6, g.vertical(3, 1));
        assertEquals(9, g.vertical(6, 1));
        assertEquals(6, g.vertical(9, -1));
        assertEquals(3, g.vertical(6, -1));
        assertEquals(5, g.horizontal(8, -1));
        assertEquals(8, g.horizontal(5, 1));
        assertEquals(-1, g.vertical(5, 1));
    }

    @Test public void orderedTilesFitAndEveryDestinationCanBeReached() {
        Random random = new Random(801);
        for (int cols = 5; cols <= 7; cols++) {
            for (int count = 1; count <= 120; count++) {
                int[] spans = new int[count];
                for (int i = 0; i < count; i++) spans[i] = 1 << random.nextInt(3);
                HomeGrid grid = new HomeGrid(cols, spans);
                boolean[][] used = new boolean[grid.rows()][cols];
                for (int i = 0; i < count; i++) {
                    // it takes the first free place it fits: a small tile leaves no gap before it
                    int first = grid.row(i) * cols + grid.column(i);
                    if (spans[i] == HomeGrid.SMALL)
                        for (int s = 0; s < first; s++) assertTrue(used[s / cols][s % cols]);
                    for (int y = grid.row(i); y < grid.row(i) + grid.height(i); y++) {
                        for (int x = grid.column(i); x < grid.column(i) + grid.width(i); x++) {
                            assertFalse(used[y][x]);
                            used[y][x] = true;
                            assertEquals(i, grid.inRow(y, x));
                        }
                    }
                }
                // Traverse every reachable entry point, including different lanes through a large tile.
                boolean[] reached = new boolean[count];
                boolean[][] visited = new boolean[grid.rows()][cols];
                visit(grid, 0, 0, reached, visited);
                for (int i = 0; i < count; i++)
                    assertTrue("unreachable " + i + " of " + count + " at " + cols, reached[i]);
            }
        }
    }

    @Test public void aSmallAppFillsTheGapAWideOneLeft() {
        // 0 0 1 1 3
        // 2 2 4 . .
        HomeGrid g = new HomeGrid(5, new int[]{2,2,2,1,1});
        assertEquals(4, g.column(3));
        assertEquals(0, g.row(3));
        assertEquals(2, g.column(4));
        assertEquals(1, g.row(4));
    }

    private static void visit(HomeGrid g, int x, int y, boolean[] reached, boolean[][] visited) {
        if (visited[y][x]) return;
        visited[y][x] = true;
        int i = g.inRow(y, x);
        reached[i] = true;
        for (int dir : new int[]{1,-1}) {
            g.inRow(y, x);
            int v = g.vertical(i, dir);
            if (v >= 0) visit(g, g.lane(v), dir > 0 ? g.row(v) : g.row(v) + g.height(v) - 1, reached, visited);
            g.inRow(y, x);
            int h = g.horizontal(i, dir);
            if (h >= 0) visit(g, g.lane(h), Math.max(g.row(h), Math.min(y, g.row(h) + g.height(h) - 1)), reached, visited);
        }
    }
}
