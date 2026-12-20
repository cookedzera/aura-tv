package app.aura.home;

/** What a menu opens from and leaves lit beside it: an app's tile, or a widget. */
interface Lit {
    /** Its menu is open: it stays risen and ringed although the menu's rows have the focus. */
    void keepLit(boolean on);

    /** Its corners' radius, px. */
    float corner();

    /** How far its focus ring reaches past it, px. */
    float litEdge();
}
