package kr.local.pocketupload;
import android.content.*;
import android.net.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.security.*;
import java.util.*;
import static android.net.NetworkCapabilities.*;

public class Upload extends ContentProvider {
    static final int BLOCK=4*1024*1024;
    public boolean onCreate(){return true;}
    public String getType(Uri uri){return null;}
    public int update(Uri u,ContentValues v,String s,String[] a){return 0;}
    public int delete(Uri u,String s,String[] a){return 0;}
    public Uri insert(Uri u,ContentValues v){return null;}
    public android.database.Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
    public synchronized Bundle call(String method,String name,Bundle args){
        getContext().enforceCallingPermission("kr.local.pocketupload.SEND","signed sender only");
        boolean preview="preview".equals(method);
        boolean once="cellularOnce".equals(method);
        if(!"kr.local.pocketrelay".equals(getCallingPackage()) || args==null ||
           (!preview && !once && !"send".equals(method)) || name==null ||
           !name.matches(preview ? "PREVIEW_[0-9]{14}_[0-9]{4,6}[.]jpg" :
               "DJI_[0-9]{14}_[0-9]{4,6}_D[.]MP4"))throw new SecurityException();
        long identity=Binder.clearCallingIdentity();
        Bundle result=new Bundle();
        try(ParcelFileDescriptor fd=args.getParcelable("file")){
            if(preview && fd.getStatSize()>256*1024)throw new IOException("미리보기 크기 초과");
            if(once && fd.getStatSize()!=args.getLong("approvedSize",-1L))throw new IOException("원본 크기 변경");
            transfer(name,fd,preview||once);
            result.putBoolean("ok",true);
        }catch(Exception e){result.putString("error",e.getClass().getSimpleName());}
        finally{Binder.restoreCallingIdentity(identity);}
        return result;
    }
    Network vpn(boolean cellular) throws IOException {
        ConnectivityManager cm=getContext().getSystemService(ConnectivityManager.class);
        Network n=cm.getActiveNetwork();
        NetworkCapabilities c=cm.getNetworkCapabilities(n);
        if(c==null || !c.hasTransport(TRANSPORT_VPN) ||
            (cellular ? (!c.hasTransport(TRANSPORT_CELLULAR)||c.hasTransport(TRANSPORT_WIFI))
                      : (!c.hasTransport(TRANSPORT_WIFI)||c.hasTransport(TRANSPORT_CELLULAR)
                         ||!c.hasCapability(NET_CAPABILITY_NOT_METERED))))
            throw new IOException("전송망 및 VPN 연결 확인 필요");
        return n;
    }
    static String hex(byte[] bytes){
        StringBuilder s=new StringBuilder();
        for(byte b:bytes)s.append(String.format(Locale.ROOT,"%02x",b&255));
        return s.toString();
    }
    static void line(OutputStream o,String s)throws IOException{
        o.write((s+"\n").getBytes("US-ASCII"));o.flush();
    }
    void transfer(String name, ParcelFileDescriptor fd,boolean cellular) throws Exception {
        long size=fd.getStatSize();
        if(size<=0)throw new IOException("파일 크기 확인 필요");
        byte[] buf=new byte[BLOCK];
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        try(FileInputStream file=new ParcelFileDescriptor.AutoCloseInputStream(fd)){

            int len;
            while((len=file.read(buf))>0)md.update(buf,0,len);
            String hash=hex(md.digest());
            Network net=vpn(cellular);
            try(Socket socket=new Socket(java.net.Proxy.NO_PROXY)){

                socket.setSoTimeout(300000);
                net.bindSocket(socket);
                socket.connect(new InetSocketAddress(BuildConfig.MINI,38471),10000);
                BufferedReader r=new BufferedReader(new InputStreamReader(socket.getInputStream(),"US-ASCII"));
                OutputStream o=socket.getOutputStream();
                line(o,name+" "+size+" "+hash);
                String answer=r.readLine();
                if("OK".equals(answer))return;
                long offset=Long.parseLong(answer);
                if(offset<0||offset>size)throw new IOException("재개 위치 오류");
                file.getChannel().position(offset);
                DataInputStream input=new DataInputStream(file);
                while(offset<size){
                    if(!net.equals(vpn(cellular)))throw new IOException("연결 변경");
                    len=(int)Math.min(BLOCK,size-offset);
                    input.readFully(buf,0,len);
                    md.update(buf,0,len);
                    line(o,hex(md.digest()));
                    o.write(buf,0,len);o.flush();
                    offset+=len;
                    if(!Long.toString(offset).equals(r.readLine()))throw new IOException("수신 확인 실패");

                }
                if(!"OK".equals(r.readLine()))throw new IOException("검증 실패");
            }
        }
    }

}
