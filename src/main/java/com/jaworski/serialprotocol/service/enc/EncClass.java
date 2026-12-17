package com.jaworski.serialprotocol.service.enc;

/** S-57 object classes the pages draw, with the class code of the S-57 object catalogue. */
enum EncClass {
    ACHARE(4, EncGroup.LINES),
    BCNCAR(5, EncGroup.MARKS),
    BCNISD(6, EncGroup.MARKS),
    BCNLAT(7, EncGroup.MARKS),
    BCNSAW(8, EncGroup.MARKS),
    BCNSPP(9, EncGroup.MARKS),
    BRIDGE(11, null),
    BUISGL(12, null),
    BOYCAR(14, EncGroup.MARKS),
    BOYISD(16, EncGroup.MARKS),
    BOYLAT(17, EncGroup.MARKS),
    BOYSAW(18, EncGroup.MARKS),
    BOYSPP(19, EncGroup.MARKS),
    CANALS(23, EncGroup.LINES),
    COALNE(30, null),
    DEPARE(42, null),
    DEPCNT(43, null),
    FAIRWY(51, EncGroup.LINES),
    GATCON(61, null),
    LNDARE(71, null),
    LIGHTS(75, EncGroup.LIGHTS),
    LOKBSN(79, null),
    MORFAC(84, null),
    NAVLNE(85, EncGroup.LINES),
    /** Underwater dangers appear together with the buoys, not at their own later scale. */
    OBSTRN(86, EncGroup.MARKS),
    PONTON(95, null),
    PYLONS(98, null),
    RECTRC(109, EncGroup.LINES),
    RESARE(112, EncGroup.LINES),
    SEAARE(119, EncGroup.NAMES),
    SLCONS(122, null),
    SOUNDG(129, EncGroup.SOUNDINGS),
    UNSARE(154, null);

    private final int code;
    private final EncGroup group;

    EncClass(int code, EncGroup group) {
        this.code = code;
        this.group = group;
    }

    /** Null when the class follows the general threshold. */
    EncGroup group() {
        return group;
    }

    /** Whether the script has a drawing for this geometry; EncClassTest compares it with the script's tables. */
    boolean draws(int primitive) {
        return switch (this) {
            case SEAARE -> true; // only its name is shown
            case DEPARE, UNSARE -> primitive == S57Reader.AREA; // a fill without an outline
            case LIGHTS, MORFAC, SOUNDG -> primitive == S57Reader.POINT;
            default -> (group == EncGroup.MARKS) == (primitive == S57Reader.POINT);
        };
    }

    /** Null when the pages do not draw the class. */
    static EncClass of(int code) {
        for (EncClass c : values()) {
            if (c.code == code) {
                return c;
            }
        }
        return null;
    }
}
