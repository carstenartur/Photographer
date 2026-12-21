package com.photographer.focusstack.dng.imageio;

import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import javax.imageio.IIOException;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.stream.ImageInputStream;

/** Full-size 14-bit Canon Bayer RAW. Directory offsets are relative to the TIFF header. */
public final class Cr2Decoder {
    static final ImageTypeSpecifier RGB = ImageTypeSpecifier.createInterleaved(
            ColorSpace.getInstance(ColorSpace.CS_LINEAR_RGB), new int[]{0,1,2}, DataBuffer.TYPE_USHORT, false, false);
    private final ImageInputStream stream;
    private final long base;
    private final int width, height, left, top, count, span, last, offset, length;
    final int columns, rows;
    private final String model;
    private final double red, blue;

    private static void check(boolean ok) throws IIOException {
        if (!ok) throw new IIOException("Unsupported or damaged CR2 (expected full Bayer RAW)");
    }

    private void seek(int position) throws IOException {
        check(position >= 0 && position < 134217728);
        stream.seek(base + position);
    }

    private int tag(int dir, int key, int type, int size) throws IOException {
        seek(dir);
        int n = stream.readUnsignedShort();
        check(n <= 512);
        for (int i = 0; i < n; i++) {
            if (stream.readUnsignedShort() == key) {
                check(stream.readUnsignedShort() == type);
                int entries = stream.readInt();
                check(size == 0 ? entries > 0 : entries == size);
                return stream.readInt();
            }
            stream.skipBytes(10);
        }
        throw new IIOException("Missing CR2 tag " + key);
    }

    public Cr2Decoder(ImageInputStream input) throws IOException {
        stream = input;
        base = stream.getStreamPosition();
        ByteOrder order = stream.getByteOrder();
        try {
            stream.setByteOrder(ByteOrder.LITTLE_ENDIAN);
            check(stream.readInt() == 0x002a4949);
            int root = stream.readInt();
            check(stream.readInt() == 0x00025243);
            int raw = stream.readInt();
            int exif = tag(root,34665,4,1);
            int maker = tag(exif,37500,7,0);
            seek(tag(root,272,2,0));
            byte[] name = new byte[32];
            stream.readFully(name);
            int end = 0;
            while (end < name.length && name[end] != 0) end++;
            model = new String(name,0,end,StandardCharsets.US_ASCII);
            int version = switch (model) {
                case "Canon EOS 7D" -> 7;
                case "Canon EOS 5D Mark III", "Canon EOS 6D" -> 10;
                case "Canon EOS 80D" -> 13;
                default -> throw new IIOException("Unsupported CR2 camera");
            };
            seek(tag(maker,224,3,17));
            short[] sensor = new short[9];
            stream.readFully(sensor,0,9);
            width = sensor[1];
            height = sensor[2];
            left = sensor[5];
            top = sensor[6];
            columns = sensor[7]+1-left;
            rows = sensor[8]+1-top;
            check(left >= 0 && top >= 0 && (left|top)%2 == 0 && columns >= 2 && rows >= 2
                    && left+columns <= width && top+rows <= height && (long) width*height <= 40000000);
            seek(tag(maker,0x4001,3,0));
            check(stream.readUnsignedShort() == version);
            stream.skipBytes(124);
            int r = stream.readUnsignedShort(), g = stream.readUnsignedShort();
            stream.skipBytes(2);
            red = (double) r/g;
            blue = (double) stream.readUnsignedShort()/g;
            check(red > 0 && red < 16 && blue > 0 && blue < 16);
            check(tag(raw,259,3,1) == 6);
            seek(tag(raw,50752,3,3));
            count = stream.readUnsignedShort();
            span = stream.readUnsignedShort();
            last = stream.readUnsignedShort();
            check(count <= 64 && span > 0 && last > 0 && count*span+last == width);
            offset = tag(raw,273,4,1);
            length = tag(raw,279,4,1);
            check(length >= 90 && (long) offset+length <= 134217728);
            seek(offset);
            stream.setByteOrder(ByteOrder.BIG_ENDIAN);
            check(stream.readInt() == 0xffd8ffc4);
            int size = stream.readUnsignedShort();
            check(size >= 2 && size <= 76);
            stream.skipBytes(size-2);
            check(stream.readUnsignedShort() == 0xffc3);
            stream.skipBytes(2);
            check(stream.readUnsignedByte() == 14 && stream.readUnsignedShort() == height);
            int pixels = stream.readUnsignedShort(), channels = stream.readUnsignedByte();
            check((channels == 2 || channels == 4) && pixels*channels == width);
        } finally {
            stream.setByteOrder(order);
            stream.seek(base);
        }
    }

    public int sensorWidth() { return width; }
    public int sensorHeight() { return height; }
    public String cameraModel() { return model; }
    public String pattern() { return model.equals("Canon EOS 7D") ? "GBRG" : "RGGB"; }

    /** Uncropped, unpacked samples in sensor row order. */
    public short[] mosaic() throws IOException {
        seek(offset);
        byte[] bytes = new byte[length];
        stream.readFully(bytes);
        short[] scan = new short[width*height];
        LosslessJpeg.decode(bytes,width,height,scan);
        short[] data = new short[scan.length];
        int index = 0;
        for (int i = 0; i <= count; i++) {
            int n = i == count ? last : span;
            for (int y = 0; y < height; y++) {
                System.arraycopy(scan,index,data,y*width+i*span,n);
                index += n;
            }
        }
        return data;
    }

    private static int clip(double v) {
        return (int) Math.min(65535,Math.max(0,v+0.5));
    }

    /** Bilinear interpolation with reflection at the active area edges. */
    public BufferedImage develop() throws IOException {
        short[] data = mosaic();
        BufferedImage image = RGB.createBufferedImage(columns,rows);
        int black = model.equals("Canon EOS 80D") ? 512 : 2048;
        int phase = model.equals("Canon EOS 7D") ? 1 : 0;
        double scale = 65535.0/(16383-black);
        int[] line = new int[columns*3];
        for (int y = 0; y < rows; y++) {
            int up = y == 0 ? width : -width, down = y == rows-1 ? -width : width;
            for (int x = 0; x < columns; x++) {
                int i = (top+y)*width+left+x;
                int a = x == 0 ? 1 : -1, b = x == columns-1 ? -1 : 1;
                double horizontal = (data[i+a]+data[i+b])*0.5;
                double vertical = (data[i+up]+data[i+down])*0.5;
                double diagonal = (data[i+up+a]+data[i+up+b]+data[i+down+a]+data[i+down+b])*0.25;
                boolean redRow = y%2 == phase, green = redRow == (x%2 == 1);
                double r = green ? (redRow ? horizontal : vertical) : (redRow ? data[i] : diagonal);
                double g = green ? data[i] : (horizontal+vertical)*0.5;
                double v = green ? (redRow ? vertical : horizontal) : (redRow ? diagonal : data[i]);
                r = Math.max(0,r-black)*red*scale;
                g = Math.max(0,g-black)*scale;
                v = Math.max(0,v-black)*blue*scale;
                line[x*3] = clip(1.7*r-.6*g-.1*v);
                line[x*3+1] = clip(-.2*r+1.4*g-.2*v);
                line[x*3+2] = clip(-.4*g+1.4*v);
            }
            image.getRaster().setPixels(0,y,columns,1,line);
        }
        return image;
    }
}
