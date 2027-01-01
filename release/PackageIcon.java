import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.HashMap;
import javax.imageio.ImageIO;

// Run in source-file mode with the same JDK used by jpackage.
class PackageIcon {
    public static void main(String[] args) throws IOException {
        var icon = ImageIO.read(Path.of("assets/ModOrbit.png").toFile());
        int size = icon.getWidth();
        var paint = icon.createGraphics();
        paint.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        var font = new Font(Font.SANS_SERIF, Font.BOLD, 300);
        var label = font.createGlyphVector(paint.getFontRenderContext(), args[0]).getOutline();
        var box = label.getBounds2D();
        double scale = Math.min(0.38 * size / box.getWidth(), 0.21 * size / box.getHeight());
        var transform = AffineTransform.getTranslateInstance(0.482 * size, 0.50 * size);
        transform.scale(scale, scale);
        transform.translate(-box.getCenterX(), -box.getCenterY());
        paint.setColor(Color.WHITE);
        paint.fill(transform.createTransformedShape(label));
        paint.dispose();

        var png = new HashMap<Integer, byte[]>();
        for (int n = 1024; n >= 16; n /= 2) {
            var frame = new BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB);
            var g = frame.createGraphics();
            g.drawImage(icon.getScaledInstance(n, n, Image.SCALE_AREA_AVERAGING), 0, 0, null);
            g.dispose();
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(frame, "png", bytes);
            png.put(n, bytes.toByteArray());
        }

        Path path = Path.of(args[1]);
        try (var out = new DataOutputStream(Files.newOutputStream(path))) {
            if (args[1].endsWith(".ico")) {
                int[] sizes = {16, 32, 64, 128, 256};
                var header = ByteBuffer.allocate(6 + 16 * sizes.length).order(ByteOrder.LITTLE_ENDIAN);
                header.putShort((short)0).putShort((short)1).putShort((short)sizes.length);
                int offset = header.capacity();
                for (int n : sizes) {
                    header.put((byte)n).put((byte)n).putShort((short)0).putShort((short)1).putShort((short)32);
                    header.putInt(png.get(n).length).putInt(offset);
                    offset += png.get(n).length;
                }
                out.write(header.array());
                for (int n : sizes) out.write(png.get(n));
            } else {
                String[] types = {"ic04","ic05","ic07","ic08","ic09","ic10","ic11","ic12","ic13","ic14"};
                int[] sizes = {16,32,128,256,512,1024,32,64,256,512};
                int length = 8;
                for (int n : sizes) length += 8 + png.get(n).length;
                out.writeBytes("icns");
                out.writeInt(length);
                for (int i = 0; i < sizes.length; i++) {
                    var data = png.get(sizes[i]);
                    out.writeBytes(types[i]);
                    out.writeInt(8 + data.length);
                    out.write(data);
                }
            }
        }
    }
}
