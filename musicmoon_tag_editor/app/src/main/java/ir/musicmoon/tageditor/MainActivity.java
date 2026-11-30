package ir.musicmoon.tageditor;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;

public class MainActivity extends Activity {
    private static final int PICK_AUDIO = 101;
    private static final int PERM = 102;
    private TextView status;
    private Button pick;

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(22, 24, 22, 24);
        root.setBackgroundColor(0xfff5f6fa);
        TextView title = new TextView(this);
        title.setText("ابزار تگ موزیک ماه"); title.setTextSize(25); title.setGravity(Gravity.CENTER);
        title.setTextColor(0xff18243a); title.setPadding(0, 12, 0, 20);
        root.addView(title, new LinearLayout.LayoutParams(-1, -2));
        TextView info = new TextView(this);
        info.setText("پاک‌سازی آفلاین اطلاعات وب در فایل‌های MP3\n\nبرنامه فیلدهای متنی تگ‌های ID3 نسخه ۲.۲، ۲.۳ و ۲.۴، تگ ID3v1 و آیتم‌های متنی APEv2 را بررسی می‌کند. نام خواننده، عنوان آهنگ، متن ترانه و کاور در حالت عادی حفظ می‌شوند. فقط نشانی‌ها و دامنه‌های وب با Music-moon.ir جایگزین می‌شوند.");
        info.setTextSize(16); info.setTextColor(0xff303846); info.setPadding(4, 8, 4, 22);
        root.addView(info);
        pick = new Button(this); pick.setText("انتخاب یک یا چند فایل MP3");
        root.addView(pick, new LinearLayout.LayoutParams(-1, -2));
        pick.setOnClickListener(new View.OnClickListener(){ public void onClick(View v){ chooseFile(); }});
        status = new TextView(this); status.setText("آماده پردازش"); status.setTextSize(15); status.setTextColor(0xff202936); status.setPadding(4, 24, 4, 12);
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));
        TextView foot = new TextView(this);
        foot.setText("تگ جایگزین: Music-moon.ir\nفایل‌های اصلی تغییر نمی‌کنند. خروجی در حافظه گوشی، پوشه MusicMoon ذخیره می‌شود. پردازش بدون اینترنت انجام می‌شود.");
        foot.setTextSize(13); foot.setTextColor(0xff626b78); foot.setPadding(4, 20, 4, 4); root.addView(foot);
        ScrollView sc = new ScrollView(this); sc.addView(root); setContentView(sc);
    }

    private void chooseFile() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, PERM); return;
        }
        Intent i = new Intent(Intent.ACTION_GET_CONTENT); i.setType("audio/*"); i.addCategory(Intent.CATEGORY_OPENABLE); i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(Intent.createChooser(i, "انتخاب فایل‌های MP3"), PICK_AUDIO); }
        catch (Exception e) { Toast.makeText(this, "مدیر فایل در دسترس نیست", Toast.LENGTH_LONG).show(); }
    }
    @Override public void onRequestPermissionsResult(int r, String[] p, int[] g) {
        super.onRequestPermissionsResult(r,p,g); if (r==PERM && g.length>0 && g[0]==PackageManager.PERMISSION_GRANTED) chooseFile();
    }
    @Override protected void onActivityResult(int r, int c, Intent data) {
        super.onActivityResult(r,c,data); if (r!=PICK_AUDIO || c!=RESULT_OK || data==null) return;
        ArrayList<Uri> uris=new ArrayList<Uri>();
        if(Build.VERSION.SDK_INT>=16 && data.getClipData()!=null) { ClipData cd=data.getClipData(); for(int i=0;i<cd.getItemCount();i++) uris.add(cd.getItemAt(i).getUri()); }
        else if(data.getData()!=null) uris.add(data.getData());
        if(uris.size()>0) processAll(uris);
    }

    private void processAll(final ArrayList<Uri> uris) {
        pick.setEnabled(false); status.setText("در حال بررسی و پردازش فایل‌ها…");
        new Thread(new Runnable() { public void run() {
            final String resultText=processUris(uris);
            runOnUiThread(new Runnable() { public void run() {
                status.setText(resultText); pick.setEnabled(true);
                Toast.makeText(MainActivity.this,"پردازش تمام شد؛ خروجی در پوشه MusicMoon است",Toast.LENGTH_LONG).show();
            }});
        }}).start();
    }
    private String processUris(ArrayList<Uri> uris) {
        int ok=0, failed=0, totalChanged=0, totalScanned=0; StringBuilder report=new StringBuilder();
        File dir=new File(Environment.getExternalStorageDirectory(), "MusicMoon");
        if(!dir.exists() && !dir.mkdirs()) return "ساخت پوشه خروجی ممکن نشد.";
        for(int i=0;i<uris.size();i++) {
            Uri uri=uris.get(i);
            try {
                String original=getDisplayName(uri); if(original==null || original.length()==0) original="track_"+(i+1)+".mp3";
                if(!original.toLowerCase().endsWith(".mp3")) { failed++; report.append("• ").append(original).append(" : فایل MP3 نیست\n"); continue; }
                byte[] bytes=readUri(uri); TagEngine.Result result=TagEngine.rewrite(bytes);
                String safe=safeName(original); int dot=safe.toLowerCase().lastIndexOf(".mp3"); String base=dot>0?safe.substring(0,dot):safe;
                File out=new File(dir,base+"_MusicMoon.mp3"); int suffix=2; while(out.exists()) out=new File(dir,base+"_MusicMoon_"+(suffix++)+".mp3");
                FileOutputStream os=new FileOutputStream(out); os.write(result.data); os.flush(); os.close();
                ok++; totalChanged+=result.changedFields; totalScanned+=result.scannedFields;
                report.append("✓ ").append(original).append("\n  فیلدهای تغییرکرده: ").append(result.changedFields).append(" | فیلدهای بررسی‌شده: ").append(result.scannedFields).append("\n  خروجی: ").append(out.getAbsolutePath()).append("\n");
                if(result.notes!=null && result.notes.length()>0) report.append("  توجه: ").append(result.notes).append("\n");
            } catch(Exception e) { failed++; report.append("× فایل ").append(i+1).append(" : ").append(e.getMessage()==null?"خطای ناشناخته":e.getMessage()).append("\n"); }
        }
        return "پایان پردازش\nموفق: "+ok+" | ناموفق: "+failed+"\nمجموع فیلدهای تغییرکرده: "+totalChanged+"\nمجموع فیلدهای بررسی‌شده: "+totalScanned+"\n\n"+report.toString();
    }
    private byte[] readUri(Uri uri) throws Exception {
        InputStream in=getContentResolver().openInputStream(uri); if(in==null)throw new Exception("خواندن فایل ممکن نشد");
        ByteArrayOutputStream out=new ByteArrayOutputStream(); byte[] buf=new byte[16384]; int n; while((n=in.read(buf))!=-1)out.write(buf,0,n); in.close(); return out.toByteArray();
    }
    private String getDisplayName(Uri uri) {
        Cursor c=null; try { c=getContentResolver().query(uri,null,null,null,null); if(c!=null && c.moveToFirst()){ int ix=c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if(ix>=0)return c.getString(ix); } }
        catch(Exception ignored){} finally { if(c!=null)c.close(); }
        return uri.getLastPathSegment();
    }
    private String safeName(String s) { return s.replaceAll("[\\\\/:*?\"<>|]","_"); }
}
