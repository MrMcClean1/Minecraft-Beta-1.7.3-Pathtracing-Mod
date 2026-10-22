import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.zip.*;

/**
 * Builds the optional "Alpha 1.1.2_01" texture pack for Beta 1.7.3 from Mojang's own Alpha and Beta client jars
 * (downloaded from Mojang's launcher servers and checked against their SHA-1, nothing of Mojang's is stored in this repo).
 *
 * Alpha 1.1.2_01 and Beta 1.7.3 share almost every texture, so the pack only carries what differs: grass, leaves and
 * water with no biome colours (Alpha's own green), and the tiles Alpha drew differently (cobblestone, cobweb, ladder,
 * rails, brick, the block-breaking cracks), Alpha's rain and particles.
 *
 * Run: java BuildAlphaPack.java [output.zip]   (default: Alpha 1.1.2_01.zip in the current folder)
 * Then put the zip in the instance's texturepacks folder and pick it under Mods and Texture Packs.
 */
public class BuildAlphaPack {
    static final String ALPHA = "daa4b9f192d2c260837d3b98c39432324da28e86", BETA = "43db9b498cb67058d2e12d394e6507722e71bb45";
    /** Tiles of terrain.png (16 per row) taken from Alpha: grass top, two leaves, brick, cobweb, cobblestone, rails, ladder, break cracks. */
    static final int[] TAKE = {0, 7, 11, 16, 52, 53, 112, 128, 240, 241, 242, 243, 244, 245, 246, 247, 248, 249};
    /** The grass side overlay Beta tints by biome: Alpha has none (its side tile has the fringe baked in). */
    static final int[] CLEAR = {38};

    public static void main(String[] a) throws Exception {
        Path out = Path.of(a.length > 0 ? a[0] : "Alpha 1.1.2_01.zip");
        try (ZipFile alpha = jar(ALPHA); ZipFile beta = jar(BETA); ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(out))) {
            BufferedImage at = png(alpha, "terrain.png"), bt = png(beta, "terrain.png");
            BufferedImage t = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
            t.getGraphics().drawImage(bt, 0, 0, null);
            for (int i : TAKE) copy(at, t, i);
            for (int i : CLEAR) for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) t.setRGB(i % 16 * 16 + x, i / 16 * 16 + y, 0);
            // Beta tints grass, tall grass, ferns, oak leaves (and mods' grass and leaves) by the biome colour maps. One flat
            // colour for every biome (Alpha had no biome colours): the brightest of Alpha's own grass and leaf tiles. Those
            // tiles are divided by it, so tinted they come out exactly as Alpha drew them; Beta's grey tall grass and ferns
            // (Alpha had none) come out in Alpha's green instead of grey.
            int grass = brightest(at, 0), leaves = brightest(at, 52);
            for (int i : new int[]{0}) untint(t, i, grass);
            for (int i : new int[]{52, 53}) untint(t, i, leaves);
            put(z, "terrain.png", t);
            put(z, "misc/grasscolor.png", flat(grass));
            put(z, "misc/foliagecolor.png", flat(leaves));
            put(z, "misc/watercolor.png", flat(0xFFFFFF));
            put(z, "environment/rain.png", png(alpha, "rain.png"));
            put(z, "particles.png", png(alpha, "particles.png"));
            BufferedImage icon = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) icon.setRGB(x, y, at.getRGB(x / 4, y / 4));
            put(z, "pack.png", icon);
            z.putNextEntry(new ZipEntry("pack.txt"));
            z.write("Alpha 1.1.2_01\nAlpha's grass, leaves and water, Alpha's tiles and rain\n".getBytes());
            z.closeEntry();
        }
        System.out.println("Wrote " + out.toAbsolutePath());
    }

    /** Per channel, the brightest value among a tile's visible pixels (RGB). */
    static int brightest(BufferedImage im, int i) {
        int r = 1, g = 1, b = 1;
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
            int c = im.getRGB(i % 16 * 16 + x, i / 16 * 16 + y);
            if ((c >>> 24) < 128) continue;
            r = Math.max(r, c >> 16 & 255); g = Math.max(g, c >> 8 & 255); b = Math.max(b, c & 255);
        }
        return r << 16 | g << 8 | b;
    }

    /** Divide a tile by a colour, so the game's tint by that colour gives the tile back. */
    static void untint(BufferedImage im, int i, int tint) {
        int tr = tint >> 16 & 255, tg = tint >> 8 & 255, tb = tint & 255;
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
            int px = i % 16 * 16 + x, py = i / 16 * 16 + y, c = im.getRGB(px, py);
            int r = Math.min(255, (c >> 16 & 255) * 255 / tr), g = Math.min(255, (c >> 8 & 255) * 255 / tg), b = Math.min(255, (c & 255) * 255 / tb);
            im.setRGB(px, py, c & 0xFF000000 | r << 16 | g << 8 | b);
        }
    }

    static BufferedImage flat(int rgb) {
        BufferedImage im = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) im.setRGB(x, y, 0xFF000000 | rgb);
        return im;
    }

    static void copy(BufferedImage from, BufferedImage to, int i) {
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) to.setRGB(i % 16 * 16 + x, i / 16 * 16 + y, from.getRGB(i % 16 * 16 + x, i / 16 * 16 + y));
    }

    static BufferedImage png(ZipFile z, String name) throws IOException {
        try (InputStream in = z.getInputStream(z.getEntry(name))) { return ImageIO.read(in); }
    }

    static void put(ZipOutputStream z, String name, BufferedImage im) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        ImageIO.write(im, "png", z);
        z.closeEntry();
    }

    /** A Mojang client jar by SHA-1, downloaded once into the temp folder. */
    static ZipFile jar(String sha) throws Exception {
        Path f = Path.of(System.getProperty("java.io.tmpdir"), "betapt-" + sha + ".jar");
        if (!Files.exists(f) || !sha1(f).equals(sha)) {
            System.out.println("Downloading " + sha + " from Mojang's launcher servers...");
            try (InputStream in = URI.create("https://launcher.mojang.com/v1/objects/" + sha + "/client.jar").toURL().openStream()) { Files.copy(in, f, StandardCopyOption.REPLACE_EXISTING); }
            if (!sha1(f).equals(sha)) throw new IOException("Downloaded file doesn't match its checksum");
        }
        return new ZipFile(f.toFile());
    }

    static String sha1(Path f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        StringBuilder s = new StringBuilder();
        for (byte b : md.digest(Files.readAllBytes(f))) s.append(String.format("%02x", b));
        return s.toString();
    }
}
