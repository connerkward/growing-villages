package io.github.connerkward.growingvillages;

/** Small deterministic place names for discovered villages (syllables picked from a hash of the id). */
final class Names {
    private Names() {}
    private static final String[] A = {"Ash", "Bram", "Cold", "Dun", "Elm", "Fen", "Glen", "Hol", "Iron", "Kest", "Lin", "Mar", "North", "Oak", "Pike", "Red", "Stone", "Thorn", "West", "Wil"};
    private static final String[] B = {"brook", "by", "dale", "field", "ford", "ham", "haven", "holm", "mere", "mont", "stead", "ton", "wick", "worth"};

    static String of(String id) {
        int h = id.hashCode() * 0x9E3779B1;
        return A[Math.floorMod(h >>> 3, A.length)] + B[Math.floorMod(h >>> 11, B.length)];
    }
}
