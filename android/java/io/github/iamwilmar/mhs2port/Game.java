package io.github.iamwilmar.mhs2port;

// What identifies this game in the user's files: the rest of the start screen is the same in every port.
// Lo que distingue a este juego en los archivos del usuario: el resto de la pantalla de inicio es igual en cada port.
final class Game {
    static final String NAME = "Monster Hunter Stories 2: Wings of Ruin";
    static final long APP_ID = 0x0100E21011446000L;
    // Versions are recognised by the build ID of the ExeFS main (bytes 0x40-0x53 of the NSO header). KNOWN_BUILDS:
    // {build ID, version, size of VERSION_FILE in that version's RomFS or null}. STRICT_VERSION: only those builds
    // (ports with address-specific patches); otherwise any build of the game is accepted with a notice.
    static final String VERSION = "1.5.2";
    static final String BUILD_ID = "e0ccc6bb309ebb8d80976a2b5d419a003ed204d2";
    static final String[][] KNOWN_BUILDS = {{"e0ccc6bb309ebb8d80976a2b5d419a003ed204d2", "1.5.2", null}};
    static final boolean STRICT_VERSION = false;
    static final String VERSION_FILE = null;  // relative to the RomFS root (null: not checked)
    static final String ROMFS_MARKER = "nativeNXx64/appshader/AppShaderPackage.mfx";  // relative to the RomFS root
    static final String UPDATE_MARKER = null;  // only present with the update applied (null: not checked)
    static final String DLC_MARKER = "data_dlc*.bin";  // in the root of each DLC RomFS; ? and * allowed (null: no DLC)
    // Files the ExeFS folder must contain besides main and main.npdm (the game's own libraries, loaded as they are).
    static final String[] EXEFS_EXTRA = {"subsdk0"};

    private Game() {}
}
