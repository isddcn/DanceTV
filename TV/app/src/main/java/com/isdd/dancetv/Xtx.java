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
        try {
            ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            int xtx=44; if(b.getInt(xtx)!=0x4e764644 || b.getInt(xtx+16)!=0x4e764248) throw new IOException("Unknown XTX header");
            int h=xtx+16+36; int w=b.getInt(h+12), height=b.getInt(h+16), fmt=b.getInt(h+28), log=b.getInt(h+108)&7;
            if((fmt!=0x44 && fmt!=0x42) || w<=0 || height<=0 || w>2048 || height>2048 || log>4) throw new IOException("Unsupported XTX texture");
            int block=xtx+16+36+120; if(b.getInt(block)!=0x4e764248 || b.getInt(block+24)!=3) throw new IOException("Missing XTX image data");
            long size=b.getLong(block+8), offset=b.getLong(block+16), begin=block+offset;
            if(size<0 || begin<0 || begin+size>bytes.length) throw new IOException("Invalid XTX data range");
            int bh=1<<log, wb=(w+3)/4, hb=(height+3)/4, bpp=fmt==0x44?16:8, widthbytes=wb*bpp, gobs=(widthbytes+63)/64;
            int tw=thumbnail?wb:w, th=thumbnail?hb:height;
            int[] pixels=new int[tw*th], colors=new int[4], alphas=new int[8];
            for(int y=0;y<hb;y++) for(int x=0;x<wb;x++) {
                int xb=x*bpp;
                long off=(long)(y/(8*bh))*512*bh*gobs+(long)(xb/64)*512*bh+((y%(8*bh))/8)*512+((xb%64)/32)*256+((y%8)/2)*64+((xb%32)/16)*32+(y%2)*16+(xb%16);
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
                    else if(xx<w&&yy<height) pixels[yy*w+xx]=col;
                }
                if(thumbnail) pixels[y*tw+x]=bestC;
            }
            return Bitmap.createBitmap(pixels,tw,th,Bitmap.Config.ARGB_8888);
        } catch(IndexOutOfBoundsException | IllegalArgumentException e) { throw new IOException("Malformed XTX",e); }
    }
}
