import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * Beta PT Modpack: downloads the classic Beta 1.7.3 mods that can't be re-shared (IndustrialCraft 2, RedPower,
 * Equivalent Exchange, Twilight Forest) from the Internet Archive's Minecraft Beta 1.7.3 Mod Archive into the
 * instance's mods folder, and checks each against the copy the pack was tested with (SHA-1).
 *
 * MultiMC and Prism Launcher run it before every launch with the instance's own Java:
 *   "$INST_JAVA" -jar "$INST_DIR/get-classic-mods.jar" "$INST_MC_DIR/mods"
 * Files already there are left alone, so after the first launch it only checks and exits.
 * Exits with 1 (the launcher then stops) if a mod is missing and can't be downloaded: starting a world without
 * IndustrialCraft or RedPower would delete their blocks from it.
 */
public final class GetClassicMods {
    private static final String BASE = "https://archive.org/download/minecraftbeta1.7.3modarchive/Minecraft%20Beta%201.7.3%20Mod%20Archive.zip/";
    // file name, name in the archive (URL-encoded), SHA-1
    private static final String[][] MODS = {
            {"IndustrialCraft²_v1.00_b173.zip", "IndustrialCraft%C2%B2_v1.00_b173.zip", "7a61b1b1ed2d295b8a391fbd0ef2d0588b7d5be0"},
            {"RedPowerCore-1.7.1_b173.zip", "RedPowerCore-1.7.1_b173.zip", "0b2ef1719af7c193019d65a70b69134aa1bfcc42"},
            {"RedPowerLogic-1.7.1_b173.zip", "RedPowerLogic-1.7.1_b173.zip", "3e073d31837d4b5b953e19975ae3d829d9a80a06"},
            {"RedPowerLighting-1.7.1_b173.zip", "RedPowerLighting-1.7.1_b173.zip", "e076ce711ebdf2a44281145b6917e7a118034592"},
            {"RedPowerWiring-1.7.1_b173.zip", "RedPowerWiring-1.7.1_b173.zip", "048a7686174471e90bd210a25970d267a5c08287"},
            {"RedPowerArray-1.7.1_b173.zip", "RedPowerArray-1.7.1_b173.zip", "3c01a4f50273d63a51ec8c98ff18f4e0e8b568df"},
            {"EquivalentExchange_Forge_3.55_b173.zip", "EquivalentExchange_Forge_3.55_b173.zip", "932b87043ecd88db7f0cdf246b962e00209647be"},
            {"twilightforest.1p4_b173.zip", "twilightforest.1p4_b173.zip", "5377f8e376fab3f8c6079a4617324d0362711137"},
    };

    public static void main(String[] args) {
        File mods = new File(args.length > 0 ? args[0] : "mods");
        if (!mods.isDirectory() && !mods.mkdirs()) {
            System.err.println("[Beta PT Modpack] Can't make the mods folder " + mods);
            System.exit(1);
        }
        int failed = 0, got = 0;
        for (String[] m : MODS) {
            File dest = new File(mods, m[0]);
            if (dest.isFile() && dest.length() > 0) continue; // there already (yours to keep, even if it's another copy)
            System.out.println("[Beta PT Modpack] Downloading " + m[0] + " from the Internet Archive");
            if (download(BASE + m[1], dest, m[2])) got++;
            else failed++;
        }
        if (got > 0) System.out.println("[Beta PT Modpack] Downloaded " + got + " classic mod(s)");
        if (failed > 0) {
            System.err.println("[Beta PT Modpack] " + failed + " classic mod(s) couldn't be downloaded. Check your internet connection and launch again,"
                    + " or put them in " + mods.getAbsolutePath() + " yourself (the list is in the pack's README).");
            System.exit(1);
        }
    }

    private static boolean download(String url, File dest, String sha1) {
        File part = new File(dest.getPath() + ".part");
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                HttpURLConnection c = open(url);
                MessageDigest md = MessageDigest.getInstance("SHA-1");
                try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                    byte[] buf = new byte[65536];
                    for (int n; (n = in.read(buf)) > 0; ) { out.write(buf, 0, n); md.update(buf, 0, n); }
                }
                String got = hex(md.digest());
                if (!got.equals(sha1)) throw new Exception("checksum " + got + ", expected " + sha1);
                if (dest.exists() && !dest.delete()) throw new Exception("can't replace " + dest);
                if (!part.renameTo(dest)) throw new Exception("can't rename " + part);
                return true;
            } catch (Exception e) {
                System.err.println("[Beta PT Modpack]   attempt " + attempt + " failed: " + e.getMessage());
                part.delete();
            }
        }
        return false;
    }

    /** Follows redirects, also between http and https (archive.org sends you to a mirror). */
    private static HttpURLConnection open(String url) throws Exception {
        for (int hops = 0; hops < 8; hops++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "BetaPT-Modpack/1.0 (classic mod downloader)");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) { url = new URL(new URL(url), c.getHeaderField("Location")).toString(); c.disconnect(); continue; }
            if (code != 200) throw new Exception("HTTP " + code);
            return c;
        }
        throw new Exception("too many redirects");
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 255));
        return s.toString();
    }
}
