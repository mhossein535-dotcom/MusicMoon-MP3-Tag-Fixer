package ir.musicmoon.tageditor;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Offline MP3 metadata cleaner. Audio frames are never decoded or re-encoded. */
public final class TagEngine {
    public static final String BRAND = "Music-moon.ir";
    private static final Pattern WEB = Pattern.compile("(?i)(?<![@a-z0-9._-])(?:(?:https?://|ftp://)|www\\.)?([a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+)(?::[0-9]{1,5})?(?:[/\\?#][^\\s\\u0000<>\\\"']*)?");
    private static final String[] KNOWN_TLDS = {"com","net","org","ir","info","biz","co","me","io","tv","app","site","online","xyz","music","blog","ir"};

    public static class Result {
        public byte[] data;
        public int changedFields;
        public int scannedFields;
        public int id3v2Frames;
        public int apeItems;
        public boolean id3v1Found;
        public String notes;
        Result(byte[] d, int c, int s, int f, int a, boolean v1, String n) {
            data=d; changedFields=c; scannedFields=s; id3v2Frames=f; apeItems=a; id3v1Found=v1; notes=n;
        }
    }

    public static Result rewrite(byte[] source) throws Exception {
        byte[] data=source.clone(); int changed=0, scanned=0, frames=0, ape=0; boolean v1=false;
        StringBuilder notes=new StringBuilder();
        // ID3v2 (versions 2.2, 2.3 and 2.4)
        if (data.length>=10 && data[0]=='I' && data[1]=='D' && data[2]=='3') {
            int version=data[3]&255;
            if(version>=2 && version<=4) {
                int size=syncSafe(data,6);
                if(size>=0 && size<=data.length-10) {
                    int flags=data[5]&255;
                    if((flags&0x80)!=0) notes.append("ID3v2 unsynchronised tag: preserved without rewriting; ");
                    else {
                        Rewrite r=rewriteId3(data,version,flags,size);
                        data=r.data; changed+=r.changed; scanned+=r.scanned; frames+=r.frames;
                    if(r.skipped>0) notes.append(r.skipped).append(" compressed/encrypted ID3 text frame(s) were preserved without editing; ");
                    }
                } else notes.append("Invalid ID3v2 size; ");
            } else notes.append("Unsupported ID3 version; ");
        }
        // APEv2 is normally immediately before ID3v1 (or at file end).
        Rewrite ar=rewriteApe(data);
        data=ar.data; changed+=ar.changed; scanned+=ar.scanned; ape+=ar.frames;
        // ID3v1 fixed-size text fields
        int v1count=rewriteId3v1(data); if(v1count>=0){v1=true; changed+=v1count; scanned+=5;}
        return new Result(data,changed,scanned,frames,ape,v1,notes.toString());
    }

    private static class Rewrite { byte[] data; int changed,scanned,frames,skipped; Rewrite(byte[]d,int c,int s,int f){this(d,c,s,f,0);} Rewrite(byte[]d,int c,int s,int f,int k){data=d;changed=c;scanned=s;frames=f;skipped=k;} }

    private static Rewrite rewriteId3(byte[] src,int ver,int flags,int tagSize) throws Exception {
        int start=10, end=10+tagSize, pos=start, changed=0, scanned=0, frameCount=0, skipped=0;
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        // Preserve extended header bytes verbatim; their size is included in tagSize.
        if((flags&0x40)!=0) {
            if(pos+4>end) return new Rewrite(src,0,0,0);
            int ext=ver==4?syncSafe(src,pos):be32(src,pos);
            if(ext<0 || ext>end-pos) return new Rewrite(src,0,0,0);
            int extTotal=ver==3?4+ext:ext;
            if(extTotal<4 || pos+extTotal>end) return new Rewrite(src,0,0,0);
            out.write(src,pos,extTotal); pos+=extTotal;
        }
        int header=ver==2?6:10;
        while(pos+header<=end) {
            if(src[pos]==0) break;
            String id=new String(src,pos,ver==2?3:4,"ISO-8859-1");
            int size=ver==2?be24(src,pos+3):(ver==4?syncSafe(src,pos+4):be32(src,pos+4));
            if(size<0 || pos+header+size>end) break;
            byte[] payload=new byte[size]; System.arraycopy(src,pos+header,payload,0,size);
            String normalized=ver==2?mapV22(id):id;
            boolean protectedFrame = ver==2 ? false : ((ver==3 && ((src[pos+9]&0xC0)!=0)) || (ver==4 && ((src[pos+9]&0x0C)!=0)));
            if(isTextLike(normalized) && protectedFrame) skipped++;
            if(isTextLike(normalized) && !protectedFrame) {
                scanned++;
                byte[] replaced=replaceFramePayload(normalized,payload);
                if(!same(payload,replaced)){payload=replaced;changed++;}
            }
            // Preserve all frame flags. Recalculate payload length after text conversion.
            byte[] fh=new byte[header]; System.arraycopy(src,pos,fh,0,header);
            if(ver==2){ int n=payload.length; fh[3]=(byte)(n>>16);fh[4]=(byte)(n>>8);fh[5]=(byte)n; }
            else if(ver==4) putSyncSafe(fh,4,payload.length);
            else putBe32(fh,4,payload.length);
            out.write(fh); out.write(payload);
            pos+=header+size; frameCount++;
        }
        // Keep padding bytes, if any, but update the tag size.
        if(pos<end) out.write(src,pos,end-pos);
        byte[] body=out.toByteArray();
        int extra=0; // The footer is part of the declared ID3v2.4 tag size.
        ByteArrayOutputStream all=new ByteArrayOutputStream();
        all.write(src,0,10); all.write(body);
        if(end+extra<src.length) all.write(src,end+extra,src.length-end-extra);
        byte[] result=all.toByteArray(); putSyncSafe(result,6,body.length);
        return new Rewrite(result,changed,scanned,frameCount,skipped);
    }

    private static String mapV22(String id) {
        if("TT2".equals(id))return "TIT2"; if("TP1".equals(id))return "TPE1"; if("TAL".equals(id))return "TALB";
        if("TRK".equals(id))return "TRCK"; if("TYE".equals(id))return "TYER"; if("TCO".equals(id))return "TCON";
        if("COM".equals(id))return "COMM"; if("ULT".equals(id))return "USLT"; if("WXX".equals(id))return "WXXX";
        if("TP2".equals(id))return "TPE2"; if("TCM".equals(id))return "TCOM"; if("TXT".equals(id))return "TEXT";
        if("TXX".equals(id))return "TXXX"; return id;
    }
    private static boolean isTextLike(String id) { return id.startsWith("T") || id.startsWith("W") || id.equals("COMM") || id.equals("USLT") || id.equals("APIC"); }

    private static byte[] replaceFramePayload(String id,byte[] p) throws Exception {
        if(p.length==0)return p;
        if(id.startsWith("W") && !id.equals("WXXX")) {
            String s=new String(p,"ISO-8859-1"), r=replaceSites(s); return r.getBytes("ISO-8859-1");
        }
        int enc=p[0]&255; Charset cs=charset(enc);
        if(id.equals("APIC")) return rewriteApic(p,cs,enc);
        if(id.equals("WXXX")) {
            int mimeEnd=findZero(p,1,1); if(mimeEnd<0)return p;
            int descEnd=findTerminator(p,mimeEnd+1,enc); if(descEnd<0)return p;
            int urlStart=descEnd+(enc==1||enc==2?2:1);
            String url=new String(p,urlStart,p.length-urlStart,"ISO-8859-1"); String repl=replaceSites(url);
            if(url.equals(repl))return p;
            ByteArrayOutputStream b=new ByteArrayOutputStream(); b.write(p,0,urlStart); b.write(repl.getBytes("ISO-8859-1")); return b.toByteArray();
        }
        int textStart=1;
        if(id.equals("COMM")||id.equals("USLT")) textStart=Math.min(4,p.length);
        String s=new String(p,textStart,p.length-textStart,cs); String r=replaceSites(s);
        if(s.equals(r))return p;
        ByteArrayOutputStream b=new ByteArrayOutputStream(); b.write(p,0,textStart); b.write(r.getBytes(cs.name())); return b.toByteArray();
    }
    private static byte[] rewriteApic(byte[] p,Charset cs,int enc) throws Exception {
        int mime=findZero(p,1,1); if(mime<0 || mime+1>=p.length)return p;
        int descStart=mime+2; int descEnd=findTerminator(p,descStart,enc); if(descEnd<0)return p;
        int term=enc==1||enc==2?2:1; String d=new String(p,descStart,descEnd-descStart,cs); String r=replaceSites(d);
        if(d.equals(r))return p;
        ByteArrayOutputStream b=new ByteArrayOutputStream(); b.write(p,0,descStart); b.write(r.getBytes(cs.name())); b.write(p,descEnd,p.length-descEnd); return b.toByteArray();
    }
    private static Charset charset(int e){ if(e==1)return Charset.forName("UTF-16"); if(e==2)return Charset.forName("UTF-16BE"); if(e==3)return Charset.forName("UTF-8"); return Charset.forName("ISO-8859-1"); }
    private static int findZero(byte[]p,int from,int step){ for(int i=from;i<p.length;i+=step)if(p[i]==0)return i; return -1; }
    private static int findTerminator(byte[]p,int from,int enc){ int step=(enc==1||enc==2)?2:1; for(int i=from;i+step<=p.length;i+=step){ if(p[i]==0 && (step==1||p[i+1]==0))return i; } return -1; }

    private static Rewrite rewriteApe(byte[] src) throws Exception {
        int id3v1=(src.length>=128 && src[src.length-128]=='T' && src[src.length-127]=='A' && src[src.length-126]=='G')?128:0;
        int footer=src.length-id3v1-32;
        if(footer<0 || !matches(src,footer,"APETAGEX"))return new Rewrite(src,0,0,0);
        int version=le32(src,footer+8), size=le32(src,footer+12), count=le32(src,footer+16), flags=le32(src,footer+20);
        if(size<32 || size>src.length-id3v1 || count<0 || count>10000)return new Rewrite(src,0,0,0);
        int tagStart=src.length-id3v1-size; boolean hasHeader=(flags&0x80000000)!=0;
        int headerStart=hasHeader?tagStart-32:tagStart;
        if(headerStart<0) return new Rewrite(src,0,0,0);
        int itemsStart=tagStart, itemsEnd=footer; int p=itemsStart, changed=0, scanned=0;
        ByteArrayOutputStream items=new ByteArrayOutputStream();
        for(int i=0;i<count && p+9<=itemsEnd;i++) {
            int valueSize=le32(src,p), itemFlags=le32(src,p+4); int keyStart=p+8, keyEnd=keyStart;
            while(keyEnd<itemsEnd && src[keyEnd]!=0)keyEnd++;
            if(keyEnd>=itemsEnd || valueSize<0 || keyEnd+1+valueSize>itemsEnd)break;
            String key=new String(src,keyStart,keyEnd-keyStart,"US-ASCII"); int valueStart=keyEnd+1;
            byte[] value=new byte[valueSize]; System.arraycopy(src,valueStart,value,0,valueSize);
            int type=(itemFlags>>1)&3;
            if(type==0) { scanned++; String text=new String(value,"UTF-8"); String rep=replaceSites(text); if(!text.equals(rep)){value=rep.getBytes("UTF-8");changed++;} }
            writeLe32(items,value.length); writeLe32(items,itemFlags); items.write(src,keyStart,keyEnd-keyStart+1); items.write(value);
            p=valueStart+valueSize;
        }
        if(p<itemsEnd) items.write(src,p,itemsEnd-p);
        byte[] itemBytes=items.toByteArray(); int newSize=itemBytes.length+32+(hasHeader?32:0);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        if(hasHeader){ byte[] h=new byte[32]; System.arraycopy(src,tagStart,h,0,32); putLe32(h,12,newSize); out.write(h); }
        out.write(itemBytes); byte[] f=new byte[32]; System.arraycopy(src,footer,f,0,32); putLe32(f,12,newSize); out.write(f);
        if(id3v1>0)out.write(src,src.length-128,128);
        byte[] result=new byte[headerStart+out.size()]; System.arraycopy(src,0,result,0,headerStart); System.arraycopy(out.toByteArray(),0,result,headerStart,out.size());
        return new Rewrite(result,changed,scanned,count);
    }

    private static int rewriteId3v1(byte[] b) throws Exception {
        int p=b.length-128; if(p<0 || b[p]!='T'||b[p+1]!='A'||b[p+2]!='G') return -1;
        int count=0; int[][] fields={{3,30},{33,30},{63,30},{93,4},{97,30}};
        for(int[] f:fields){ String s=new String(b,p+f[0],f[1],"ISO-8859-1"); String r=replaceSites(s); if(!s.equals(r)){ byte[] x=r.getBytes("ISO-8859-1"); for(int i=0;i<f[1];i++) b[p+f[0]+i]=(byte)(i<x.length?x[i]:0); count++; } }
        return count;
    }

    private static String replaceSites(String input) {
        String prepared=input;
        String[] aliases={"Tune Music","Tune-Music","tune-music.ir","Rozblog","rozblog.com","Lux Blog","LuxBlog","luxblog.ir","Music Baran","MusicBaran","Radio Javan","RadioJavan","Music Fa","Music-Fa","Musicema","Musicdel","Beeptunes","Avang Music"};
        for(String alias:aliases) prepared=prepared.replaceAll("(?i)(?<![\\p{L}\\p{N}])"+Pattern.quote(alias)+"(?![\\p{L}\\p{N}])",Matcher.quoteReplacement(BRAND));
        Matcher m=WEB.matcher(prepared); StringBuffer out=new StringBuffer();
        while(m.find()) {
            String host=m.group(1).toLowerCase(Locale.US);
            boolean domain=hasKnownTld(host);
            if(domain && !host.equals("music-moon.ir")) m.appendReplacement(out,Matcher.quoteReplacement(BRAND));
            else m.appendReplacement(out,Matcher.quoteReplacement(m.group()));
        }
        m.appendTail(out); return out.toString();
    }
    private static boolean hasKnownTld(String host){ int dot=host.lastIndexOf('.'); if(dot<0)return false; String t=host.substring(dot+1).toLowerCase(Locale.US); for(String x:KNOWN_TLDS)if(x.equals(t))return true; return t.length()>=2 && t.length()<=24; }
    private static boolean matches(byte[]b,int p,String s){ if(p<0||p+s.length()>b.length)return false; for(int i=0;i<s.length();i++)if(b[p+i]!=(byte)s.charAt(i))return false; return true; }
    private static int syncSafe(byte[]b,int p){ if(p+4>b.length)return -1; return ((b[p]&127)<<21)|((b[p+1]&127)<<14)|((b[p+2]&127)<<7)|(b[p+3]&127); }
    private static void putSyncSafe(byte[]b,int p,int n){ b[p]=(byte)((n>>21)&127);b[p+1]=(byte)((n>>14)&127);b[p+2]=(byte)((n>>7)&127);b[p+3]=(byte)(n&127); }
    private static int be32(byte[]b,int p){ return ((b[p]&255)<<24)|((b[p+1]&255)<<16)|((b[p+2]&255)<<8)|(b[p+3]&255); }
    private static int be24(byte[]b,int p){ return ((b[p]&255)<<16)|((b[p+1]&255)<<8)|(b[p+2]&255); }
    private static void putBe32(byte[]b,int p,int n){b[p]=(byte)(n>>24);b[p+1]=(byte)(n>>16);b[p+2]=(byte)(n>>8);b[p+3]=(byte)n;}
    private static int le32(byte[]b,int p){ return (b[p]&255)|((b[p+1]&255)<<8)|((b[p+2]&255)<<16)|((b[p+3]&255)<<24); }
    private static void putLe32(byte[]b,int p,int n){b[p]=(byte)n;b[p+1]=(byte)(n>>8);b[p+2]=(byte)(n>>16);b[p+3]=(byte)(n>>24);}
    private static void writeLe32(ByteArrayOutputStream o,int n){o.write(n&255);o.write((n>>8)&255);o.write((n>>16)&255);o.write((n>>24)&255);}
    private static boolean same(byte[]a,byte[]b){ if(a.length!=b.length)return false; for(int i=0;i<a.length;i++)if(a[i]!=b[i])return false; return true; }
}
