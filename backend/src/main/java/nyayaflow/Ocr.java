package nyayaflow;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.springframework.stereotype.Component;

/** Turns an upload into page images and located lines of text. Runs entirely on this machine. */
@Component
public class Ocr {
    static final int LONG_SIDE = 2400;

    public record Word(String t, double[] b) {}
    public record Line(String key, int no, String text, List<Word> words) {}
    public record PageResult(int no, int width, int height, byte[] png, List<Line> lines) {}

    /** The type found in the file itself; the name and the browser's claim are not trusted. */
    public static String mediaType(byte[] d) {
        if (d.length > 4 && d[0] == '%' && d[1] == 'P' && d[2] == 'D' && d[3] == 'F') return "application/pdf";
        if (d.length > 8 && (d[0] & 0xff) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') return "image/png";
        if (d.length > 3 && (d[0] & 0xff) == 0xff && (d[1] & 0xff) == 0xd8 && (d[2] & 0xff) == 0xff) return "image/jpeg";
        return null;
    }

    public List<PageResult> read(byte[] file, String mediaType, int maxPages) throws IOException, InterruptedException {
        Path tmp = Files.createTempDirectory("ocr");
        try {
            if (mediaType.equals("application/pdf")) {
                Path pdf = Files.write(tmp.resolve("in.pdf"), file);
                run(60, "pdftoppm", "-png", "-scale-to", "" + LONG_SIDE, "-l", "" + (maxPages + 1), pdf.toString(), tmp.resolve("page").toString());
            } else {
                Files.write(tmp.resolve("page-1.png"), normalise(file));
            }
            List<Path> images;
            try (Stream<Path> s = Files.list(tmp)) { images = s.filter(p -> p.toString().endsWith(".png")).sorted().toList(); }
            if (images.isEmpty()) throw new IOException("No pages could be read");
            if (images.size() > maxPages) throw new IOException("More than " + maxPages + " pages");
            List<PageResult> out = new ArrayList<>();
            for (int i = 0; i < images.size(); i++) out.add(page(images.get(i), i + 1));
            return out;
        } finally {
            try (Stream<Path> s = Files.list(tmp)) { for (Path p : s.toList()) Files.delete(p); }
            Files.delete(tmp);
        }
    }

    private PageResult page(Path image, int no) throws IOException, InterruptedException {
        byte[] png = Files.readAllBytes(image);
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
        String tsv = run(120, "tesseract", image.toString(), "stdout", "-l", "eng+hin", "tsv");
        return new PageResult(no, img.getWidth(), img.getHeight(), png, parse(tsv, no, img.getWidth(), img.getHeight()));
    }

    static List<Line> parse(String tsv, int page, double w, double h) {
        Map<String, List<Word>> lines = new LinkedHashMap<>();
        for (String row : tsv.split("\n")) {
            String[] c = row.split("\t", 12);
            if (c.length < 12 || !c[0].equals("5") || c[11].isBlank()) continue;
            double x = Double.parseDouble(c[6]), y = Double.parseDouble(c[7]);
            lines.computeIfAbsent(c[2] + "/" + c[3] + "/" + c[4], _ -> new ArrayList<>()).add(new Word(c[11].strip(),
                new double[] {round(x / w), round(y / h), round((x + Double.parseDouble(c[8])) / w), round((y + Double.parseDouble(c[9])) / h)}));
        }
        List<Line> out = new ArrayList<>();
        for (List<Word> words : lines.values()) {
            int n = out.size() + 1;
            out.add(new Line("p%d-l%02d".formatted(page, n), n, String.join(" ", words.stream().map(Word::t).toList()), words));
        }
        return out;
    }

    private static double round(double v) { return Math.clamp(Math.round(v * 10000) / 10000.0, 0, 1); }

    private static byte[] normalise(byte[] file) throws IOException {
        BufferedImage in;
        try (var stream = ImageIO.createImageInputStream(new ByteArrayInputStream(file))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IOException("The image can't be read");
            var reader = readers.next();
            reader.setInput(stream);
            if ((long) reader.getWidth(0) * reader.getHeight(0) > 60_000_000L) throw new IOException("The image is too large");
            in = reader.read(0);
        }
        double scale = Math.min(1, (double) LONG_SIDE / Math.max(in.getWidth(), in.getHeight()));
        BufferedImage out = new BufferedImage((int) (in.getWidth() * scale), (int) (in.getHeight() * scale), BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(in, 0, 0, out.getWidth(), out.getHeight(), java.awt.Color.WHITE, null);
        g.dispose();
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(out, "png", bytes);
        return bytes.toByteArray();
    }

    private static String run(int seconds, String... command) throws IOException, InterruptedException {
        Path out = Files.createTempFile("cmd", ".out");
        try {
            var builder = new ProcessBuilder(command).redirectOutput(out.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().put("OMP_THREAD_LIMIT", "1");
            Process p = builder.start();
            if (!p.waitFor(seconds, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new IOException(command[0] + " took too long"); }
            if (p.exitValue() != 0) throw new IOException(command[0] + " could not read the file");
            return Files.readString(out, StandardCharsets.UTF_8);
        } finally { Files.delete(out); }
    }
}
