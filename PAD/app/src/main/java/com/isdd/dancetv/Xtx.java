package com.isdd.dancetv;

import android.graphics.Bitmap;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Decodes BC3 XTX mip zero, the texture format observed in the sample. */
final class Xtx {
    private static int u8(byte[] b,int p) { return b[p]&255; }
    private static int rgb565(int v) { int r=(v>>11)&31,g=(v>>5)&63,b=v&31; return ((r*255/31)<<16)|((g*255/63)<<8)|(b*255/31); }
    private static int mix(int a,int b,int wa,int wb,int div) {
        int r=(((a>>16)&255)*wa+((b>>16)&255)*wb)/div;
        int g=(((a>>8)&255)*wa+((b>>8)&255)*wb)/div;
        int bl=((a&255)*wa+(b&255)*wb)/div; return (r<<16)|(g<<8)|bl;
    }
    static Bitmap decode(byte[] bytes) throws IOException {
        return decode(bytes, false);
    }

    /**
     * thumbnail=true：BC3 是 4x4 块编码，解码时每块只输出一个代表像素（取块内不透明度最高的点），
     * 直接产出约 1/4 尺寸位图。全尺寸 pictogram（1024x512）解码要 int[] 2MB + Bitmap 2MB，
     * 播放视频时堆紧张会 OOM；缩略解码把这一步压到约 256KB，专供动作提示图使用。
     * 封面/背景等需要原尺寸的地方仍走 decode(bytes) 全尺寸路径，不受影响。
     */
    static Bitmap decode(byte[] bytes, boolean thumbnail) throws IOException {
        return decode(bytes, thumbnail, Integer.MAX_VALUE);
    }

    static Bitmap decode(byte[] bytes, boolean thumbnail, int maxLongEdge) throws IOException {
        return decode(bytes, thumbnail, maxLongEdge, Integer.MAX_VALUE);
    }

    static Bitmap decode(byte[] bytes, boolean thumbnail, int maxLongEdge, int maxPixels) throws IOException {
        Bitmap output = null;
        boolean complete = false;
        try {
            ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            int xtx=44; boolean dds=b.getInt(xtx)==0x20534444;
            if(!dds && (b.getInt(xtx)!=0x4e764644 || b.getInt(xtx+16)!=0x4e764248)) throw new IOException("Unknown texture header");
            int h=xtx+16+36; int w=b.getInt(h+12), height=b.getInt(h+16), fmt=b.getInt(h+28), log=b.getInt(h+108)&7;
            if(dds){ w=b.getInt(xtx+16); height=b.getInt(xtx+12); int fourcc=b.getInt(xtx+84); fmt=fourcc==0x35545844?0x44:fourcc==0x31545844?0x42:0; log=0; }
            if((fmt!=0x44 && fmt!=0x42) || w<=0 || height<=0 || w>2048 || height>2048 || log>4) throw new IOException("Unsupported XTX texture");
            int block=xtx+16+36+120; if(!dds && (b.getInt(block)!=0x4e764248 || b.getInt(block+24)!=3)) throw new IOException("Missing XTX image data");
            long begin=dds?xtx+128:block+b.getLong(block+16), size=dds?bytes.length-begin:b.getLong(block+8);
            if(size<0 || begin<0 || begin+size>bytes.length) throw new IOException("Invalid XTX data range");
            int bh=1<<log, wb=(w+3)/4, hb=(height+3)/4, bpp=fmt==0x44?16:8, widthbytes=wb*bpp, gobs=(widthbytes+63)/64;
            int sample = 1;
            while ((Math.max(w, height) + sample - 1) / sample > maxLongEdge
                    || (long) ((w + sample - 1) / sample) * ((height + sample - 1) / sample) > maxPixels) {
                sample *= 2;
            }
            int tw = thumbnail ? wb : (w + sample - 1) / sample;
            int th = thumbnail ? hb : (height + sample - 1) / sample;
            output = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
            // 写入一组解码扫描行，避免同时持有原尺寸位图和同样大的像素数组。
            int[] pixels = new int[tw * 4], colors = new int[4], alphas = new int[8];
            for (int y = 0; y < hb; y++) {
                int firstRow = thumbnail ? y : (y * 4 + sample - 1) / sample;
                int endRow = thumbnail ? y + 1 : Math.min(th, ((y + 1) * 4 + sample - 1) / sample);
                if (endRow <= firstRow) continue;
                for(int x=0;x<wb;x++) {
                    int xb=x*bpp;
                    long off=dds?(long)(y*wb+x)*bpp:(long)(y/(8*bh))*512*bh*gobs+(long)(xb/64)*512*bh+((y%(8*bh))/8)*512+((xb%64)/32)*256+((y%8)/2)*64+((xb%32)/16)*32+(y%2)*16+(xb%16);
                    if(off+bpp>size) throw new IOException("Invalid XTX block offset");
                    int p=(int)(begin+off);long ai=0;int colorOffset=p;
                    if(fmt==0x44) { int a0=u8(bytes,p),a1=u8(bytes,p+1);alphas[0]=a0;alphas[1]=a1;
                        if(a0>a1) for(int i=1;i<=6;i++) alphas[i+1]=((7-i)*a0+i*a1)/7;
                        else {for(int i=1;i<=4;i++)alphas[i+1]=((5-i)*a0+i*a1)/5;alphas[6]=0;alphas[7]=255;}
                        for(int i=0;i<6;i++)ai|=(long)u8(bytes,p+2+i)<<(8*i);colorOffset+=8;
                    }
                    int c0=u8(bytes,colorOffset)|(u8(bytes,colorOffset+1)<<8),c1=u8(bytes,colorOffset+2)|(u8(bytes,colorOffset+3)<<8);
                    colors[0]=rgb565(c0);colors[1]=rgb565(c1);boolean transparent=fmt==0x42 && c0<=c1;
                    colors[2]=transparent?mix(colors[0],colors[1],1,1,2):mix(colors[0],colors[1],2,1,3);colors[3]=transparent?0:mix(colors[0],colors[1],1,2,3);
                    long ci=((long)b.getInt(colorOffset+4))&0xffffffffL;
                    int bestA=-1,bestC=0;
                    for(int py=0;py<4;py++)for(int px=0;px<4;px++){int i=py*4+px,xx=x*4+px,yy=y*4+py;int index=(int)((ci>>(2*i))&3);int alpha=fmt==0x44?alphas[(int)((ai>>(3*i))&7)]:(transparent&&index==3?0:255);
                        int col=(alpha<<24)|colors[index];
                        if(thumbnail){ if(alpha>bestA){bestA=alpha;bestC=col;} }
                        else if(xx<w&&yy<height&&xx%sample==0&&yy%sample==0) pixels[(yy / sample - firstRow) * tw + xx / sample]=col;
                    }
                    if(thumbnail) pixels[x] = bestC;
                }
                output.setPixels(pixels, 0, tw, 0, firstRow, tw, endRow - firstRow);
            }
            complete = true;
            return output;
        } catch(IndexOutOfBoundsException | IllegalArgumentException e) {
            throw new IOException("Malformed XTX",e);
        } finally {
            if (!complete && output != null) output.recycle();
        }
    }
}
