import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Beta PT Modpack: downloads the classic Beta 1.7.3 mods that can't be re-shared (IndustrialCraft 2, RedPower,
 * Equivalent Exchange, Twilight Forest, and from Tekkit Classic: Advanced Machines, Wireless Redstone, Balkon's
 * WeaponMod) from the Internet Archive's Minecraft Beta 1.7.3 Mod Archive into the instance's mods folder, and
 * checks each against the copy the pack was tested with (SHA-1).
 *
 * MineFactory Reloaded (its IC2-compatible build), Elevator, Redstone Logic Gates (repacked without the Forge it
 * bundles) and Force Field Engine are here too.
 *
 * Some come as the archive has them, others need unpacking first (KIND below):
 *   Advanced Machines is saved as zAdvanced_Machines_b173.zip: it has to load after IndustrialCraft (whose blocks
 *     otherwise get registered under its name, and a world's IC2 ores go missing)
 *   Wireless Redstone's archive file holds the mod and its five add-ons as zips of their own (its blocks drop
 *     the numbers they asked for, not the ones they got: EE Balance's ClassicIdFix sets them right)
 *   WeaponMod's classes are in a folder meant for minecraft.jar; they're put in a zip of their own, without its
 *     copies of two Minecraft classes (PlayerEntity, LivingEntity), which would undo the other mods' changes to them
 *     (EE Balance adds what WeaponMod's LivingEntity added); its settings file goes in .minecraft
 *
 * MultiMC and Prism Launcher run it before every launch with the instance's own Java:
 *   "$INST_JAVA" -jar "$INST_DIR/get-classic-mods.jar" "$INST_MC_DIR/mods"
 * Files already there are left alone, so after the first launch it only checks and exits.
 * Exits with 1 (the launcher then stops) if a mod is missing and can't be downloaded: starting a world without
 * IndustrialCraft or RedPower would delete their blocks from it.
 */
public final class GetClassicMods {
    private static final String BASE = "https://archive.org/download/minecraftbeta1.7.3modarchive/Minecraft%20Beta%201.7.3%20Mod%20Archive.zip/";
    // file name, name in the archive (URL-encoded), SHA-1[, kind]
    private static final String[][] MODS = {
            {"IndustrialCraft²_v1.00_b173.zip", "IndustrialCraft%C2%B2_v1.00_b173.zip", "7a61b1b1ed2d295b8a391fbd0ef2d0588b7d5be0"},
            {"RedPowerCore-1.7.1_b173.zip", "RedPowerCore-1.7.1_b173.zip", "0b2ef1719af7c193019d65a70b69134aa1bfcc42"},
            {"RedPowerLogic-1.7.1_b173.zip", "RedPowerLogic-1.7.1_b173.zip", "3e073d31837d4b5b953e19975ae3d829d9a80a06"},
            {"RedPowerLighting-1.7.1_b173.zip", "RedPowerLighting-1.7.1_b173.zip", "e076ce711ebdf2a44281145b6917e7a118034592"},
            {"RedPowerWiring-1.7.1_b173.zip", "RedPowerWiring-1.7.1_b173.zip", "048a7686174471e90bd210a25970d267a5c08287"},
            {"RedPowerArray-1.7.1_b173.zip", "RedPowerArray-1.7.1_b173.zip", "3c01a4f50273d63a51ec8c98ff18f4e0e8b568df"},
            {"EquivalentExchange_Forge_3.55_b173.zip", "EquivalentExchange_Forge_3.55_b173.zip", "932b87043ecd88db7f0cdf246b962e00209647be"},
            {"twilightforest.1p4_b173.zip", "twilightforest.1p4_b173.zip", "5377f8e376fab3f8c6079a4617324d0362711137"},
            {"zAdvanced_Machines_b173.zip", "Advanced_Machines_b173.zip", "c044b16508b69881d1522d54f8ebd46d5f434c8d"},
            {"WirelessRedstone14.zip", "wireless-redstone-v1.4_b173.zip", "fd712b3af5b1ebdea761c5fd1b60c56a2dd2f2fa", "inner-zips"},
            {"WeaponMod-5.2.1-betapt.zip", "Balkons_Weaponmod_b173.zip", "d5706743b05d99545336021be79fb94c05c10907", "weaponmod"},
            {"MinefactoryReloaded_Client_1.1.2-IC2Compat_b173.zip", "MinefactoryReloaded_Client_1.1.2-IC2Compat_b173.zip", "4e966af6f203fb80ce0d87a00fc6011716561743"},
            {"elevator-v16_b173.zip", "elevator-v16_b173.zip", "03037e6f1fb24bbdff0e95ac20c4c8fc5b4935d9"},
            {"LogicalGates-4.1.2-betapt.zip", "MoareAIs_Logical_Gates_%5Bv4.1.2%5D_b173.zip", "ac116fcc22c2767600632a3766bf3348d88051cd", "logicgates"},
            // not in the archive.org copy; the Minecraft Mod Archive's own file store has it
            {"ForceField_1-0_b173.zip", "https://b2.mcarchive.net/file/mcarchive/9132b0a985173458295a7899422ae854fefd17ea11fc5465784eb570b2473e46/ForceField_1-0_1-7-3_into_mods_folder.zip", "de162de833238ae14b651f7ca87eec34e7975575"},
    };

    public static void main(String[] args) {
        File mods = new File(args.length > 0 ? args[0] : "mods");
        if (!mods.isDirectory() && !mods.mkdirs()) {
            System.err.println("[Beta PT Modpack] Can't make the mods folder " + mods);
            System.exit(1);
        }
        fixMineFactoryConfig(mods);
        int failed = 0, got = 0;
        for (String[] m : MODS) {
            File dest = new File(mods, m[0]);
            if (dest.isFile() && dest.length() > 0) continue; // there already (yours to keep, even if it's another copy)
            System.out.println("[Beta PT Modpack] Downloading " + m[0] + " from the Internet Archive");
            String kind = m.length > 3 ? m[3] : "";
            File into = kind.isEmpty() ? dest : new File(mods, m[1] + ".download");
            if (download(m[1].startsWith("http") ? m[1] : BASE + m[1], into, m[2]) && (kind.isEmpty() || unpack(kind, into, mods))) got++;
            else failed++;
            if (!kind.isEmpty()) into.delete();
        }
        if (got > 0) System.out.println("[Beta PT Modpack] Downloaded " + got + " classic mod(s)");
        if (failed > 0) {
            System.err.println("[Beta PT Modpack] " + failed + " classic mod(s) couldn't be downloaded. Check your internet connection and launch again,"
                    + " or put them in " + mods.getAbsolutePath() + " yourself (the list is in the pack's README).");
            System.exit(1);
        }
    }

    /**
     * MineFactory Reloaded animates its conveyor and harvester faces with a texture effect on a sprite number Apron hands
     * out as a negative one; StationAPI then paints the animation over the grass block's top. MineFactory's own option
     * AnimateBlockFaces=false uses still pictures instead, so it is set here (config/mod_MineFactory.cfg) before the game starts.
     */
    private static void fixMineFactoryConfig(File mods) {
        try {
            File parent = mods.getAbsoluteFile().getParentFile();
            if (parent == null) return;
            File cfg = new File(new File(parent, "config"), "mod_MineFactory.cfg");
            java.util.List<String> lines = cfg.isFile() ? java.nio.file.Files.readAllLines(cfg.toPath(), java.nio.charset.StandardCharsets.UTF_8) : new java.util.ArrayList<String>();
            boolean found = false, changed = false;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).startsWith("AnimateBlockFaces=")) {
                    found = true;
                    if (!lines.get(i).equals("AnimateBlockFaces=false")) { lines.set(i, "AnimateBlockFaces=false"); changed = true; }
                }
            }
            if (!found) { lines.add("AnimateBlockFaces=false"); changed = true; }
            if (!changed) return;
            cfg.getParentFile().mkdirs();
            java.nio.file.Files.write(cfg.toPath(), lines, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            System.err.println("[Beta PT Modpack] Couldn't set MineFactory's AnimateBlockFaces option: " + e);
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

    /** Takes a mod out of an archive file that doesn't go in the mods folder as it is (see KIND above). */
    private static boolean unpack(String kind, File archive, File mods) {
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(archive))) {
            if (kind.equals("inner-zips")) { // every zip inside, as a file of its own
                for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                    String name = e.getName().substring(e.getName().lastIndexOf('/') + 1);
                    if (e.isDirectory() || !name.endsWith(".zip")) continue;
                    try (OutputStream out = new FileOutputStream(new File(mods, name))) { copy(in, out); }
                }
                return true;
            }
            if (kind.equals("logicgates")) { // the mod's classes and picture, without the Forge it comes with (the pack has Forge) and the PDFs
                File zip = new File(mods, "LogicalGates-4.1.2-betapt.zip.part");
                try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
                    for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                        String n = e.getName();
                        if (e.isDirectory() || n.startsWith("Minecraft Forge") || n.endsWith(".pdf") || n.contains("/Documentation/")) continue;
                        out.putNextEntry(new ZipEntry(n));
                        copy(in, out);
                        out.closeEntry();
                    }
                }
                File dest = new File(mods, "LogicalGates-4.1.2-betapt.zip");
                return (!dest.exists() || dest.delete()) && zip.renameTo(dest);
            }
            // weaponmod: the minecraft.jar folder into a zip, less Minecraft's own classes; the settings into .minecraft
            String folder = "Files for minecraft.jar/";
            File zip = new File(mods, "WeaponMod-5.2.1-betapt.zip.part");
            try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
                for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                    String n = e.getName();
                    if (n.endsWith("/weaponmod.properties") && !n.contains(folder)) {
                        File props = new File(mods.getAbsoluteFile().getParentFile(), "weaponmod.properties");
                        if (!props.exists()) try (OutputStream o = new FileOutputStream(props)) { copy(in, o); }
                        continue;
                    }
                    int at = n.indexOf(folder);
                    if (at < 0 || e.isDirectory()) continue;
                    String inner = n.substring(at + folder.length());
                    if (inner.equals("gs.class") || inner.equals("ls.class") || inner.isEmpty()) continue;
                    out.putNextEntry(new ZipEntry(inner));
                    copy(in, out);
                    out.closeEntry();
                }
            }
            File dest = new File(mods, "WeaponMod-5.2.1-betapt.zip");
            return (!dest.exists() || dest.delete()) && zip.renameTo(dest);
        } catch (Exception e) {
            System.err.println("[Beta PT Modpack]   couldn't unpack " + archive.getName() + ": " + e.getMessage());
            return false;
        }
    }

    private static void copy(InputStream in, OutputStream out) throws java.io.IOException { // (Java 8: no transferTo)
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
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
