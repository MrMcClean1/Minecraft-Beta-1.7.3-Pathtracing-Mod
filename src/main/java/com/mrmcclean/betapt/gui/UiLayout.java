package com.mrmcclean.betapt.gui;

/**
 * Responsive grid layout for Beta b1.7.3 GUI screens.
 * Computes margins, panel width, column widths, row step, button height, title Y, and footer Y
 * dynamically from screen dimensions so buttons never overlap or clip at any window size or GUI scale.
 */
public final class UiLayout {
    public final int screenW, screenH;
    public final int marginX, panelW, panelLeft, gapX;
    public final int top, rowStep, btnH, totalRows;
    public final int titleY, footerY;

    public UiLayout(int screenW, int screenH, int totalRows, boolean hasTitle, boolean hasFooter) {
        this(screenW, screenH, totalRows, hasTitle, hasFooter, 316);
    }

    public UiLayout(int screenW, int screenH, int totalRows, boolean hasTitle, boolean hasFooter, int maxPanelW) {
        this.screenW = Math.max(160, screenW);
        this.screenH = Math.max(120, screenH);
        this.totalRows = Math.max(1, totalRows);

        this.marginX = Math.max(4, Math.min(16, this.screenW / 32));
        int availW = Math.max(120, this.screenW - 2 * this.marginX);
        this.panelW = Math.min(availW, maxPanelW);
        this.panelLeft = (this.screenW - this.panelW) / 2;
        this.gapX = Math.max(2, Math.min(6, this.panelW / 64));

        int topReserve = hasTitle ? Math.max(14, Math.min(28, this.screenH / 10)) : 4;
        int bottomReserve = hasFooter ? Math.max(12, Math.min(20, this.screenH / 14)) : 4;
        int availH = Math.max(this.totalRows * 13, this.screenH - topReserve - bottomReserve);
        int rawStep = availH / this.totalRows;
        this.rowStep = Math.max(13, Math.min(24, rawStep));
        int gapY = this.rowStep >= 22 ? 4 : (this.rowStep >= 18 ? 2 : 1);
        this.btnH = Math.max(12, Math.min(20, this.rowStep - gapY));

        int blockH = (this.totalRows - 1) * this.rowStep + this.btnH;
        int freeH = this.screenH - topReserve - bottomReserve - blockH;
        this.top = topReserve + Math.max(0, freeH / 2);
        this.titleY = Math.max(2, (this.top - 8) / 2);
        int afterLast = this.top + blockH;
        this.footerY = Math.min(this.screenH - 10, afterLast + Math.max(2, (this.screenH - afterLast - 8) / 2));
    }

    public int rowY(int row) { return this.top + row * this.rowStep; }

    public int colX(int col, int cols) {
        int totalGap = this.gapX * Math.max(0, cols - 1);
        int usable = Math.max(cols, this.panelW - totalGap);
        int base = usable / cols;
        int rem = usable % cols;
        int x = this.panelLeft;
        for (int i = 0; i < col; i++) x += base + (i < rem ? 1 : 0) + this.gapX;
        return x;
    }

    public int colW(int col, int cols) {
        int totalGap = this.gapX * Math.max(0, cols - 1);
        int usable = Math.max(cols, this.panelW - totalGap);
        return usable / cols + (col < usable % cols ? 1 : 0);
    }

    public int centerW(int preferredW) { return Math.min(this.panelW, Math.max(60, preferredW)); }
    public int centerX(int w) { return (this.screenW - w) / 2; }
}
