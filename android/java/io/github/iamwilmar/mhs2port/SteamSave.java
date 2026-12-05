package io.github.iamwilmar.mhs2port;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

// MH Stories 2's Steam saves (Settings → Saves, SaveFiles). A slot is the Switch's file with a 0x30-byte header and 8 zero
// bytes after it, encrypted with Blowfish (ECB, each 32-bit word byte-swapped before and after, as Capcom does it), the key
// one of 755 made from the Steam account (AsteriskAmpersand and Andoryuuta's MHST2-Save-Tools and MHS2SaveKeygen, read
// from its AndoStories2Tool.exe):
//   seed = TABLE[steamId32 % 755]; a xorshift128 started from Marsaglia's constants with w = seed ^ 0xac9365 and run 100
//   rounds; the key is 56 characters of CHARSET, each the next number % 96.
// With only 755 keys a Steam save opens without knowing its account: the right key turns its last 8 bytes into zeros.
// The header: 01 00 00 00 00 00 00 00 18 00 00 00, the SHA-1 of the plain body from 0x40 (words byte-swapped),
// 70 80 80 00, the key's JAMCRC, 8 zeros. The account's 32-bit ID is also in the body, at 8407304.
final class SteamSave {
    static final int PC_SIZE = 8421552, SWITCH_SIZE = 8421496;
    private static final int HEADER = 0x30, SHA_START = 0x40, STEAM_ID_AT = 8407304, KEY_COUNT = 755;
    private static final long STEAM64_BASE = 0x0110000100000000L;  // (76561197960265728)
    private static final byte[] CHARSET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_!#$%&'()*+,-./:;<=>?@[\\]^_`{|}~ "
                    .getBytes(StandardCharsets.US_ASCII);
    private static final int[] TABLE = {
            0x1693c111, 0x8ccf6e75, 0x630a9246, 0xc3152c2c, 0x29fe3197, 0xa9b178e6, 0xa9e32a1d, 0xa4628c96,
            0x6823a656, 0x65511ca2, 0x215313e1, 0x5f790151, 0x6ff1fbe5, 0xc2823f34, 0xed455cdd, 0xa9611346,
            0x38eb7837, 0x2df42e0c, 0xf1646e5d, 0x269d8d6f, 0x5a4b6c9a, 0xf7d92109, 0xcf025d04, 0x928bc2ca,
            0x062a211a, 0x2da0f71e, 0x078e83b9, 0x0bdcf6fb, 0x0f6d3f30, 0x77921a65, 0x2ff985de, 0x8306baca,
            0xf979fba7, 0xfc2329d5, 0x01e320dd, 0x1e926740, 0xec9c5fd4, 0x50dc4bb8, 0xef4fbf8c, 0x709afc48,
            0xe2f02afa, 0x94a3b032, 0x4e4ac345, 0xa6829504, 0xd4205208, 0x6ecdfe92, 0x9484c282, 0x03676363,
            0xc5e366b7, 0xb3443c4c, 0x377a38a8, 0xa27524cd, 0x5b3013a4, 0x605b3c94, 0x8bb74af3, 0x5d8bcfef,
            0xe48aa4ec, 0xd094adbe, 0x1fb229e1, 0x0eb75d80, 0x6e332744, 0x244bd0da, 0x4a40de7b, 0xfc646dbf,
            0x18b3d217, 0x9f344c62, 0x8a67854f, 0xd92697b7, 0xb29467d8, 0x46a3e7bd, 0xe20f18eb, 0x550b8897,
            0x5fed0915, 0xc27c00f4, 0x3952faa1, 0xc6ec6cb5, 0x033170e2, 0xc1a78241, 0xf582811c, 0x321e5883,
            0x084009c9, 0x374b2f15, 0xd6c7936f, 0x3b64b2d4, 0x5c73032e, 0x7369b1c1, 0x7c1b4c67, 0x0840dabb,
            0xda515462, 0xffe9f15d, 0x5eb5e0f9, 0xfeb7cefd, 0xf99c9447, 0x61510c2a, 0x35e22ab8, 0x5fce756d,
            0x00c589d9, 0x4f606297, 0xeaafdabc, 0xb3fb1d27, 0x8a17bc95, 0x7cfa6f78, 0x7423c316, 0xed7c4c25,
            0x7bdf819e, 0xe071a6b6, 0xe3a04624, 0x536dca16, 0x451263c8, 0xe1be9c9e, 0x8b01a526, 0xe6f934cb,
            0x61d30b11, 0xaa636d87, 0x8a924108, 0x6277af43, 0xdf3e86ed, 0xed8a491f, 0x816da838, 0x48895653,
            0x2faec925, 0xf7d78ce0, 0x766a8180, 0xee7aba09, 0x4cbd6c1a, 0x299c657e, 0x4c8f9a54, 0x997c5be6,
            0x502ce1a1, 0x8c57bed4, 0x076a7636, 0x09c851b0, 0xbe3252e6, 0x40e04cfa, 0xf6fc7588, 0x6cce8f57,
            0x135152ab, 0x82ee806f, 0xf1936c46, 0x4c776c50, 0xe0e4251d, 0x113a321e, 0xad53a9a7, 0x3470d38f,
            0x682a73e6, 0x480d681a, 0xde1e44e0, 0xd61d9611, 0x68cdc5a4, 0xe7048dce, 0xf9f1b253, 0x1bd1c4fa,
            0x4c5032b2, 0x6b754bb7, 0xa8902b47, 0x5d215ba6, 0xb83efea7, 0xc152c0b5, 0x3e9e3a69, 0x03ff66d2,
            0x2dea44cc, 0x3455ec63, 0x6344ac6c, 0x8cd7d431, 0xa5cbdfda, 0xbe8b3a41, 0xccc01f28, 0x80041210,
            0x9a8f0050, 0x65891be3, 0x01d66fcf, 0x47c8d7fa, 0x87a709c4, 0x9496ca6b, 0x6c3a1546, 0xd8f496b7,
            0x31a007fe, 0x7c6a33cb, 0x6b6b1603, 0xc403fcce, 0xb304cc58, 0x2a0d9de2, 0x5d0aad74, 0x8c2462ce,
            0xfb235258, 0x622a03e2, 0x152d3374, 0x8b49a6d7, 0xfc4e9641, 0x6547c7fb, 0x1a2bb396, 0x278f18c3,
            0x1b96c6a5, 0x4d318501, 0xff394344, 0x0eee2f8e, 0x00c111c3, 0xe00fe183, 0x7d9ee862, 0x0b82ec90,
            0x4f269481, 0x0b7d70f1, 0x45118f9f, 0x4a60698a, 0x132366ce, 0x000c09da, 0x2e98fb8c, 0xcf1447f6,
            0x84865a42, 0x7d4e3d63, 0x52548f8c, 0x5d26722a, 0x495ca5da, 0x0e009264, 0x7907a2f2, 0x5e702de0,
            0x88c840cb, 0x1af1f23d, 0xf5bec954, 0x802fdc92, 0x0d9e3e22, 0xaa5bf631, 0x2326000b, 0xdf7afd3f,
            0xdd45b5a2, 0x6799f9dd, 0x62087c94, 0xe6558eb2, 0x1d72d659, 0x95fe32ff, 0x327ce92f, 0x1a5f0e3e,
            0x59b93005, 0xc25590ce, 0x8d68f940, 0x4e90a479, 0x28ee28c0, 0x2b2d1f45, 0x8b853749, 0x67aa9802,
            0x10ada894, 0xf524979b, 0x0f098a5a, 0x92fabc8e, 0xeffec66a, 0x62b3b09a, 0x3677952f, 0xc3c6aecd,
            0x5b92ba61, 0x52cf2775, 0xf1a5c239, 0xb233662b, 0xc42f2e27, 0x12548a0e, 0x66645d7d, 0xcaa61e73,
            0xdddd0a30, 0xe45036f5, 0xf32b22b6, 0x15b953ee, 0x02c247ad, 0x3b4f7b68, 0x2c346f2b, 0x485502e2,
            0x5f2e16a1, 0x66a32a64, 0x71d83e27, 0xae61f1f6, 0xb91ae5b5, 0x395cfeeb, 0x2e27eaa8, 0x17aad66d,
            0x00d1c22e, 0x64b0afe7, 0x73cbbba4, 0x4a468761, 0x5d3d9322, 0x90868cc6, 0x53585441, 0xd5710c4d,
            0xfd026676, 0x9eabd1db, 0xc8f2f3fe, 0x8c072cfa, 0x0be14db9, 0x9aedc557, 0x136d2304, 0x8306508b,
            0x55e9f598, 0x7693b2c6, 0x01948250, 0x989dd3ea, 0xef9ae37c, 0x515970fe, 0x067c219b, 0x7cafc602,
            0x1f50458c, 0xf57e6e4c, 0x98d926f3, 0x6bd177fb, 0x32a7eca5, 0x45a0dc33, 0xdca98d89, 0x331dc58d,
            0x441af51b, 0xdd13a4a1, 0xaa149437, 0x34700194, 0x43773102, 0xda7e60b8, 0x7aab0f6c, 0x251231ee,
            0x9772123a, 0xf99ac950, 0x07a47e59, 0xdfb48cb9, 0x87ba886a, 0x4b925491, 0x05036fa0, 0x79f9834e,
            0xb2b881ca, 0xaa4e6250, 0x0091d2c6, 0x25147292, 0x727cad65, 0xac46f6c9, 0x55cb09c2, 0xb81760a9,
            0xcf10503f, 0x56190185, 0x211e3113, 0xbf7aa4b0, 0xc87d9426, 0x5174c59c, 0x2673f50a, 0xb6cce89b,
            0xc1cbd80d, 0x90700dc1, 0xe7773d57, 0x7e7e6ced, 0x09795c7b, 0x971dc9d8, 0xe01af94e, 0x7913a8f4,
            0x0e149862, 0x9eab85f3, 0xe9acb565, 0xbb5d5e02, 0xcc5a6e94, 0x55533f2e, 0x22540fb8, 0xbc309a1b,
            0xcb37aa8d, 0x523efb37, 0x2539cba1, 0xb586d630, 0xc281e6a6, 0xa2466f43, 0xd5415fd5, 0x4c480e6f,
            0x3b4f3ef9, 0xa52bab5a, 0x7c40eada, 0x4b4e1f1f, 0xcc7befca, 0x5abc770a, 0xe0d5f146, 0x4c2254ea,
            0x0f7b52fa, 0xa9ad14d2, 0x2232630b, 0x54a605cc, 0xc9ba8891, 0x9b4b6b0b, 0x90dbac84, 0x7c4cfea2,
            0xe9e88703, 0x88c930d4, 0x0013b41a, 0x24a46cc5, 0xe85d2bfd, 0xbdb6c8af, 0xd0dba1ac, 0x8e9cbba0,
            0xaa10fd24, 0xf890a2c0, 0x0d19d99a, 0x84eb9d1f, 0x9fc43dd4, 0xa7cafe5e, 0xcc0874f0, 0x60b6892d,
            0xbba3c726, 0x69a2492e, 0x872ad757, 0x66107ca4, 0x98ed7808, 0xe654c465, 0x969d8cc8, 0xb5801796,
            0x1ad1cd58, 0xca7e47d0, 0x701d487e, 0xb9346b3f, 0x9b0cd550, 0x6ffc6a8a, 0x14ec03f4, 0x28e13cad,
            0xaf4938ef, 0x503ca5e4, 0x84bf8ce4, 0x896854f1, 0xd3580e0d, 0x89b4eb5c, 0x7b887383, 0x35e42138,
            0x15a096ac, 0xdc83b4c6, 0xaefae25c, 0x4b9d134e, 0xef31ec18, 0x4c618d12, 0x22928e04, 0x1079b93a,
            0xa1c1de36, 0x27186511, 0x7dfc09a4, 0x90baf500, 0x13623613, 0xab585203, 0x83c7b295, 0x9ec758ec,
            0x422fe55e, 0x273521d5, 0x485bfe5b, 0xfc5d2f85, 0x064a7693, 0xa9467726, 0xcd347efc, 0xc827bb71,
            0xa83cd038, 0x3aabb84d, 0x518f0270, 0x7c126041, 0x11ada64b, 0xed71cf1d, 0x7ac8f8cf, 0xc9cc236c,
            0x41d2ad63, 0x9290bc2c, 0x96e906b8, 0x7988ba51, 0x18045e0c, 0x4b5d630e, 0x91614377, 0x5e993a06,
            0x07385393, 0xe990c44a, 0x8f1e66f2, 0x99c265ad, 0xf66ba5e3, 0x2b413fe2, 0xdac3fe19, 0x0d68af20,
            0xf82aee1c, 0x8403ad67, 0x050254cd, 0x5558e68c, 0xa2bb395c, 0x63621dcb, 0x53d30467, 0x42dc2222,
            0xb675c10e, 0x435255d0, 0x0ce6d8d2, 0x94253f34, 0x8859f547, 0x583d4bce, 0x59d483ce, 0x415b0add,
            0x12ee99af, 0xcc188979, 0x27510753, 0x8026796d, 0x029938c1, 0xa2e1c91c, 0x9ac44dbc, 0xaaf4b39b,
            0x40c5cda4, 0x469dc3dd, 0x4bd85231, 0xcfae53a3, 0xc1d5d120, 0x2fa0b500, 0x2d4eea11, 0x6b813fe8,
            0x0773f277, 0x9d2566f3, 0x93308d6c, 0x47c5022a, 0x153f6011, 0x86fccd7e, 0x4d82b1fb, 0xa274be47,
            0xf6234dfc, 0x52738c6f, 0x68151412, 0x46be1bdf, 0xa2b341b3, 0x37babb1d, 0x2688f95c, 0x0cf6e67a,
            0x27ac6083, 0xa5b5e4ca, 0xd2b2d45c, 0x4bbb85e6, 0x3cbcb570, 0x875b3272, 0x2cf0ba86, 0xd5bb4ef5,
            0x5b30f852, 0x8f1b14bf, 0x90b24114, 0x09bb10ae, 0x7ebc2038, 0xf16fb432, 0xccf52182, 0x65681785,
            0x7b3a8a70, 0x33e23988, 0xd1e196dc, 0xcc7a7347, 0xfa9f8008, 0xb37f5f31, 0x61bc490d, 0x9a60c2bd,
            0x03699307, 0x746ea391, 0xea0a3632, 0x95d4650f, 0xbfbc957f, 0xc8bba5e9, 0x51b2f453, 0x26b5c4c5,
            0xb8d15166, 0xcfd661f0, 0x56df304a, 0x21d800dc, 0xb1671d4d, 0xc6602ddb, 0xffc7d1d5, 0x88c0e143,
            0x11c9b0f9, 0x66ce806f, 0xf8aa15cc, 0x8fad255a, 0x16a474e0, 0x61a34476, 0xf11c59e7, 0xc264d95d,
            0x5b6d88e7, 0x438969cd, 0xc3a6b36a, 0x5aafe2d0, 0x424b03fa, 0x58965250, 0xb68d1e3a, 0x902b74f1,
            0x791851d5, 0x37b154eb, 0x5ed23b21, 0xc63a16a9, 0xb13d263f, 0x2f59b39c, 0x585e830a, 0xc157d2b0,
            0xb650e226, 0x26efffb7, 0x51e8cf21, 0xf35edf0c, 0xea45ee4d, 0xc168bd8e, 0xd8738ccf, 0x97321a08,
            0x8e292b49, 0xa504788a, 0xbc1f49cb, 0x3b875504, 0x229c6445, 0xf29cb53b, 0xeb87847a, 0xc0aad7b9,
            0xd9b1e6f8, 0x96f0703f, 0xe1eb70e2, 0xf8f041a3, 0xd3dd1260, 0xcac62321, 0x8587b5e6, 0x9c9c84a7,
            0xb7b1d764, 0x59571787, 0x404c26c6, 0x6b617505, 0xc4802f3e, 0xdd9b1e7f, 0xf6b64dbc, 0xefad7cfd,
            0x7c3c485b, 0x6527791a, 0xd3e77099, 0x27efc442, 0xf21f52c6, 0x9edc41fd, 0xb43238d5, 0x2d3b696f,
            0xb521d367, 0x70ea4047, 0x1da5ce7c, 0x84ac9fc6, 0xce6f3c5b, 0x2de7e1e5, 0xb4eeb05f, 0xc3e980c9,
            0x0f4578d2, 0x6b48e276, 0xf241b3cc, 0x8546835a, 0x1b2216f9, 0x6c25266f, 0xf52c77d5, 0x822b4743,
            0x12945ad2, 0xb6783423, 0xc17f04b5, 0x42f33536, 0x57c8a9ef, 0x63d35bc1, 0x8ddd3aed, 0x496efa75,
            0xd9d1e7e4, 0x68015ac1, 0x7c0d4a76, 0x90233fe1, 0x4b5c1e13, 0x3228e797, 0xf9743432, 0x7fe0469c,
            0xe51c853f, 0x2e40569a, 0xa8d42434, 0xa08d7ff9, 0x6bd1ac5c, 0xed45def2, 0x26190d57, 0x3b1c3def,
            0x989a336b, 0x8fe12728, 0xb66c1bed, 0xa1170fae, 0xc5766267, 0xd20d7624, 0xeb804ae1, 0xfcfb5ea2,
            0x23429173, 0x34398530, 0xa403aa24, 0xb378be67, 0x8af582a2, 0x9d8e96e1, 0xf9effb28, 0xee94ef6b,
            0xd719d3ae, 0xc062c7ed, 0x1fdb083c, 0x08a01c7f, 0x4f341127, 0x584f0564, 0x61c239a1, 0x76b92de2,
            0x12d8402b, 0x05a35468, 0x3c2e68ad, 0x2b557cee, 0xf4ecb33f, 0xe397a77c, 0xa0f67a19, 0xb78d6e5a,
            0x8e00529f, 0x997b46dc, 0xfd1a2b15, 0xea613f56, 0xd3ec0393, 0xc49717d0, 0x1b2ed801, 0x0c55cc42,
            0x422a6160, 0x55517523, 0x6cdc49e6, 0x7ba75da5, 0x1fc6306c, 0x08bd242f, 0x313018ea, 0x264b0ca9,
            0xf9f2c378, 0xee89d73b, 0xade80a5e, 0xba931e1d, 0x831e22d8, 0x9465369b, 0xf0045b52, 0xe77f4f11,
            0xdef273d4, 0xc9896797, 0x1630a846, 0x014bbc05, 0x46dfb15d, 0x51a4a51e, 0x682999db, 0x7f528d98,
            0x1b33e051, 0x0c48f412, 0x35c5c8d7, 0x22bedc94, 0xfd071345, 0xea7c0706, 0xa91dda63, 0xbe66ce20,
            0x87ebf2e5, 0x9090e6a6, 0xf4f18b6f, 0xe38a9f2c, 0xda07a3e9, 0xcd7cb7aa, 0x12c5787b, 0x05be6c38,
            0x581681ee, 0x4f6d95ad, 0x76e0a968, 0x619bbd2b, 0x05fad0e2, 0x1281c4a1, 0x2b0cf864, 0x3c77ec27,
            0xe3ce23f6, 0xf4b537b5, 0xb7d4ead0, 0xa0affe93, 0x9922c256, 0x8e59d615, 0xea38bbdc, 0xfd43af9f,
            0xc4ce935a, 0xd3b58719, 0x0c0c48c8, 0x1b775c8b,
    };

    private SteamSave() {}

    // The key for a 32-bit Steam account ID
    static byte[] key(long steamId32) {
        int seed = TABLE[(int) ((steamId32 & 0xFFFFFFFFL) % KEY_COUNT)];
        int y = 0x159a55e5, z = 0x1f123bb5, w = 0x5491333, v = seed ^ 0xac9365, x = 0;
        for (int i = 0; i < 100; i++) {
            x = y;
            y = z;
            z = w;
            int k = 0x65ac9365 >>> (v & 3);
            int a = v ^ k;
            int e = k ^ (a >>> 3) ^ (a >>> 4) ^ (a << 3) ^ (a << 4);
            v ^= e;
            int t = v ^ (v << 15);
            w = w ^ t ^ (t >>> 4) ^ (w >>> 21);
        }
        byte[] out = new byte[56];
        for (int i = 0; i < out.length; i++) {
            int t = x ^ (x << 15);
            x = y;
            y = z;
            z = w;
            w = (w ^ t) ^ ((t ^ (w >>> 17)) >>> 4);
            out[i] = CHARSET[(int) ((w & 0xFFFFFFFFL) % CHARSET.length)];
        }
        return out;
    }

    // A 64-bit Steam ID (7656119...) to the 32-bit account ID; -1 if it isn't one
    static long accountId(long steamId64) {
        long id = steamId64 - STEAM64_BASE;
        return id > 0 && id <= 0xFFFFFFFFL ? id : -1;
    }

    static long parseSteamId(String text) {
        try {
            long v = Long.parseLong(text.trim());
            return accountId(v) > 0 ? v : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // A Steam slot, decrypted: every key is tried, the one that turns the last 8 bytes into zeros opens it
    static byte[] decrypt(byte[] file) throws java.io.IOException {
        if (file.length != PC_SIZE) throw new java.io.IOException("not a Steam save slot");
        byte[] tail = Arrays.copyOfRange(file, file.length - 8, file.length);
        for (int k = 0; k < KEY_COUNT; k++) {
            byte[] key = keyAt(k);
            byte[] t = crypt(tail, key, false);
            boolean zero = true;
            for (byte b : t) zero &= b == 0;
            if (zero) return crypt(file, key, false);
        }
        throw new java.io.IOException("no key opens it (not a MH Stories 2 Steam save?)");
    }

    // The key of the k-th seed (the same 755 keys whatever the account)
    private static byte[] keyAt(int k) {
        return key(k);  // (k < 755: TABLE[k % 755] is TABLE[k])
    }

    // A decrypted Steam slot to the Switch's
    static byte[] toSwitch(byte[] plain) {
        byte[] out = new byte[SWITCH_SIZE];
        System.arraycopy(plain, 0, out, 0, 0xC);
        System.arraycopy(plain, 0xC + HEADER, out, 0xC, SWITCH_SIZE - 0xC);
        return out;
    }

    // A Switch slot to the Steam one for that account, encrypted
    static byte[] fromSwitch(byte[] sw, long steamId64) throws java.io.IOException {
        if (sw.length != SWITCH_SIZE) throw new java.io.IOException("not a Switch save slot");
        long id32 = accountId(steamId64);
        if (id32 < 0) throw new java.io.IOException("that isn't a Steam ID");
        byte[] body = new byte[PC_SIZE];
        System.arraycopy(sw, 0xC, body, 0xC + HEADER, SWITCH_SIZE - 0xC);  // (the header goes over the first 0x30)
        body[STEAM_ID_AT] = (byte) id32;
        body[STEAM_ID_AT + 1] = (byte) (id32 >>> 8);
        body[STEAM_ID_AT + 2] = (byte) (id32 >>> 16);
        body[STEAM_ID_AT + 3] = (byte) (id32 >>> 24);
        byte[] key = key(id32);
        byte[] header = header(body, key);
        System.arraycopy(header, 0, body, 0, HEADER);
        return crypt(body, key, true);
    }

    private static byte[] header(byte[] body, byte[] key) throws java.io.IOException {
        byte[] h = new byte[HEADER];
        h[0] = 1;
        h[8] = 0x18;
        byte[] sha;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(body, SHA_START, body.length - SHA_START);
            sha = swapWords(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new java.io.IOException("no SHA-1 here");
        }
        System.arraycopy(sha, 0, h, 12, 20);
        h[32] = 0x70;
        h[33] = (byte) 0x80;
        h[34] = (byte) 0x80;
        h[35] = 0;
        int crc = jamcrc(key);
        h[36] = (byte) crc;
        h[37] = (byte) (crc >>> 8);
        h[38] = (byte) (crc >>> 16);
        h[39] = (byte) (crc >>> 24);
        return h;
    }

    // CRC-32 without the final inversion (crccheck's CrcJamcrc)
    private static int jamcrc(byte[] data) {
        int c = 0xFFFFFFFF;
        for (byte b : data) {
            c ^= b & 0xFF;
            for (int k = 0; k < 8; k++) c = (c >>> 1) ^ (0xEDB88320 & -(c & 1));
        }
        return c;
    }

    private static byte[] swapWords(byte[] d) {
        byte[] o = new byte[d.length];
        for (int i = 0; i + 3 < d.length; i += 4) {
            o[i] = d[i + 3];
            o[i + 1] = d[i + 2];
            o[i + 2] = d[i + 1];
            o[i + 3] = d[i];
        }
        return o;
    }

    private static byte[] crypt(byte[] data, byte[] key, boolean encrypt) throws java.io.IOException {
        try {
            Cipher c = Cipher.getInstance("Blowfish/ECB/NoPadding");
            c.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "Blowfish"));
            return swapWords(c.doFinal(swapWords(data)));
        } catch (java.security.GeneralSecurityException e) {
            throw new java.io.IOException("Blowfish: " + e.getMessage());
        }
    }
}
