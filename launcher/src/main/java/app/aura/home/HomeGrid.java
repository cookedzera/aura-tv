package app.aura.home;

/**
 * Packing for Aura's scrolling grid: every tile takes the first place it fits, so a small one
 * fills the gap a wide one left at the end of a row. A tile has a single identity even when
 * several slots point at it. Uniform homes keep the plain arithmetic instead.
 */
final class HomeGrid {
    static final int SMALL = 1, WIDE = 2, LARGE = 4;
    final int columns;
    private final int[] slots, x, y, sizes;
    private int rows;
    private int laneX, laneY;

    HomeGrid(int columns, int[] sizes) {
        if (columns < 2) throw new IllegalArgumentException("columns");
        this.columns = columns;
        this.sizes = sizes;
        x = new int[sizes.length];
        y = new int[sizes.length];
        slots = new int[columns * (sizes.length * 2 + 1)];
        int open = 0;
        for (int i = 0; i < sizes.length; i++) {
            int width = width(i), height = height(i);
            while (slots[open] != 0) open++;
            int pos = open;
            while (!fits(pos, width, height)) pos++;
            x[i] = pos % columns;
            y[i] = pos / columns;
            for (int r = 0; r < height; r++)
                for (int c = 0; c < width; c++) slots[pos + r * columns + c] = i + 1;
            rows = Math.max(rows, y[i] + height);
        }
    }

    private boolean fits(int pos, int width, int height) {
        if (pos % columns + width > columns) return false;
        for (int r = 0; r < height; r++)
            for (int c = 0; c < width; c++) if (slots[pos + r * columns + c] != 0) return false;
        return true;
    }

    int column(int i) { return x[i]; }
    int row(int i) { return y[i]; }
    int rows() { return rows; }
    int width(int i) { return sizes[i] == WIDE || sizes[i] == LARGE ? 2 : 1; }
    int height(int i) { return sizes[i] == LARGE ? 2 : 1; }

    private int at(int col, int row) {
        return slots[row * columns + col] - 1;
    }

    private static int clamp(int n, int start, int count) {
        return Math.max(start, Math.min(n, start + count - 1));
    }

    // Forward through a wide tile stays in the column (or row) that entered it.
    int lane(int i) {
        return clamp(laneX, x[i], width(i));
    }

    int inRow(int row, int col) {
        if (row < 0 || row >= rows) return -1;
        int c = clamp(col, 0, columns);
        for (int d = 0; d < columns; d++) {
            if (c - d >= 0 && at(c - d, row) >= 0) return enter(c - d, row);
            if (c + d < columns && at(c + d, row) >= 0) return enter(c + d, row);
        }
        return -1;
    }

    private int enter(int col, int row) {
        laneX = col;
        laneY = row;
        return at(col, row);
    }

    int vertical(int i, int direction) {
        return inRow(y[i] + (direction < 0 ? -1 : height(i)), lane(i));
    }

    int horizontal(int i, int direction) {
        int row = clamp(laneY, y[i], height(i));
        int start = x[i] + (direction < 0 ? -1 : width(i));
        for (int pass = 0; pass < height(i); pass++) {
            for (int col = start; col >= 0 && col < columns; col += direction)
                if (at(col, row) >= 0) return enter(col, row);
            row = y[i] + (row == y[i] ? 1 : 0);
        }
        return -1;
    }
}
