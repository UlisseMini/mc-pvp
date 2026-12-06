package practice.core;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.*;

/** Durable local gzip outbox. The only network destination is literal loopback;
 * no redirects, proxy, Minecraft channel, authentication or external service. */
public final class RemoteCaptureUpload implements AutoCloseable {
    public static final int PORT=8766;
    private static final Pattern CAPTURE_NAME=Pattern.compile("(a-client-[A-Za-z0-9-]+-events)(?:-part[0-9]+)?\\.jsonl\\.gz");
    private final Path captures,outbox;
    private final int port;
    private final Queue<Properties> registrations=new ConcurrentLinkedQueue<>();
    private final Queue<Part> closedParts=new ConcurrentLinkedQueue<>();
    private final Map<Path,Part> backlog=new LinkedHashMap<>();
    private final Thread worker;
    private boolean recovered;
    private volatile boolean closing;
    private volatile String status="local outbox idle";
    private long pollMillis=2000;
    public RemoteCaptureUpload(Path directory){this(directory,PORT);}
    RemoteCaptureUpload(Path directory,int port){
        captures=directory.resolve("captures");outbox=directory.resolve("remote-outbox");this.port=port;
        worker=new Thread(this::work,"practice-local-upload");worker.setDaemon(true);worker.start();
    }
    /** Persist the session identity and return the writer's notification for each successfully closed part. */
    public Consumer<Path> register(String session,String host,Path first){
        if(!session.matches("r[0-9a-f]{32}"))throw new IllegalArgumentException("Invalid local session");
        Properties p=new Properties();p.setProperty("session",session);p.setProperty("host",host);p.setProperty("first",first.getFileName().toString());registrations.add(p);
        return file->closedParts.add(new Part(p,file,true));
    }
    public String status(){return status;}
    private void work(){
        while(!closing){try{scan();}catch(Exception e){status="local backlog retained: "+e.getClass().getSimpleName()+": "+e.getMessage();}
            try{Thread.sleep(pollMillis);}catch(InterruptedException e){if(closing)break;}}
        try{scan();}catch(Exception ignored){}
    }
    private void scan()throws Exception{
        if(!recovered){recover();recovered=true;}
        Properties p;
        while((p=registrations.peek())!=null){
            Files.createDirectories(outbox);
            Path dest=outbox.resolve(p.getProperty("first")+".properties");
            Path tmp=Files.createTempFile(outbox,"pending-",".tmp");
            try{
                try(OutputStream out=Files.newOutputStream(tmp)){p.store(out,"Local remote capture backlog; never sent through Minecraft");}
                Files.move(tmp,dest,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
                registrations.remove();
            }finally{Files.deleteIfExists(tmp);}
        }
        Part closed;
        while((closed=closedParts.poll())!=null)backlog.put(closed.file,closed);
        Iterator<Part> parts=backlog.values().iterator();
        while(parts.hasNext()){
            Part part=parts.next();
            Path ack=outbox.resolve(part.file.getFileName()+".ack");
            Path rejected=outbox.resolve(part.file.getFileName()+".rejected");
            if(Files.exists(ack)||Files.exists(rejected)){parts.remove();continue;}
            if(!part.complete())continue;
            try{
                if(upload(part,ack)){parts.remove();pollMillis=2000;}
            }catch(RejectedPartException bad){
                Files.createDirectories(outbox);
                Files.write(rejected,(bad.getMessage()+"\n").getBytes(StandardCharsets.UTF_8),StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING);
                status="local part rejected (retained on disk): "+part.file.getFileName()+" ("+bad.getMessage()+")";
                parts.remove();
            }catch(ConnectException unavailable){
                status="local backlog retained: ConnectException: "+unavailable.getMessage();
                pollMillis=Math.min(30000L,pollMillis*2L);
                // Local receiver is down; avoid hashing and retrying every queued part in this cycle.
                break;
            }catch(Exception transientError){
                status="local backlog retained: "+transientError.getClass().getSimpleName()+": "+transientError.getMessage();
                break;
            }
        }
        if(backlog.isEmpty())pollMillis=2000;
    }
    private static final class RejectedPartException extends IOException {
        RejectedPartException(String message){super(message);}
    }
    private void recover()throws IOException{
        if(!Files.isDirectory(outbox))return;
        Map<String,Properties> sessions=new HashMap<>();
        try(DirectoryStream<Path> descriptors=Files.newDirectoryStream(outbox,"*.properties")){
            for(Path descriptor:descriptors){
                try{
                    Properties meta=new Properties();try(InputStream in=Files.newInputStream(descriptor)){meta.load(in);}
                    String first=meta.getProperty("first","");
                    if(!first.isEmpty())sessions.put(first,meta);
                }catch(IOException|IllegalArgumentException corrupt){
                    status="skipped corrupt outbox descriptor: "+descriptor.getFileName();
                }
            }
        }
        if(sessions.isEmpty()||!Files.isDirectory(captures))return;
        try(DirectoryStream<Path> files=Files.newDirectoryStream(captures,"a-client-*.jsonl.gz")){
            List<Path> sorted=new ArrayList<>();
            for(Path file:files){
                if(!Files.exists(outbox.resolve(file.getFileName()+".ack"))
                        &&!Files.exists(outbox.resolve(file.getFileName()+".rejected")))sorted.add(file);
            }
            Collections.sort(sorted);
            for(Path file:sorted){
                Matcher name=CAPTURE_NAME.matcher(file.getFileName().toString());
                if(!name.matches())continue;
                Properties meta=sessions.get(name.group(1)+".jsonl.gz");
                if(meta!=null)backlog.put(file,new Part(meta,file,false));
            }
        }
    }
    private static final class Part {
        final Properties meta;
        final Path file;
        boolean verified;
        long checkedSize=-1;
        FileTime checkedAt;
        String sha256;
        long sha256Size=-1;
        Part(Properties meta,Path file,boolean verified){this.meta=meta;this.file=file;this.verified=verified;}
        String digest(long size)throws Exception{
            if(sha256!=null&&sha256Size==size)return sha256;
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(InputStream in=Files.newInputStream(file)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)digest.update(b,0,n);}
            StringBuilder hex=new StringBuilder(64);for(byte b:digest.digest())hex.append(String.format("%02x",b&255));
            sha256=hex.toString();sha256Size=size;return sha256;
        }
        boolean complete(){
            if(verified)return true;
            try{
                BasicFileAttributes attrs=Files.readAttributes(file,BasicFileAttributes.class);
                if(attrs.size()==checkedSize&&attrs.lastModifiedTime().equals(checkedAt))return false;
                // Recovered files may include a writer's partial file. Verify its gzip trailer and footer.
                try(BufferedReader in=new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(file)),StandardCharsets.UTF_8))){
                    String line,last="";while((line=in.readLine())!=null)last=line;
                    verified=last.contains("\"type\":\"capture_end\"");
                }catch(EOFException|ZipException incomplete){
                    verified=false;
                }
                checkedSize=attrs.size();checkedAt=attrs.lastModifiedTime();
                return verified;
            }catch(IOException e){return false;}
        }
    }
    private boolean upload(Part part,Path ack)throws Exception{
        Properties meta=part.meta;Path file=part.file;
        long size=Files.size(file);if(size>32L*1024*1024){status="local part exceeds ingest limit; retained "+file.getFileName();return false;}
        String sha=part.digest(size);
        HttpURLConnection c=(HttpURLConnection)new URL("http","127.0.0.1",port,"/practice/capture").openConnection(Proxy.NO_PROXY);
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(1000);c.setReadTimeout(5000);c.setRequestMethod("POST");c.setDoOutput(true);c.setFixedLengthStreamingMode(size);
        c.setRequestProperty("Content-Type","application/gzip");c.setRequestProperty("X-Practice-Session",meta.getProperty("session"));c.setRequestProperty("X-Practice-Part",file.getFileName().toString());
        c.setRequestProperty("X-Practice-Host",Base64.getEncoder().encodeToString(meta.getProperty("host","").getBytes(StandardCharsets.UTF_8)));c.setRequestProperty("X-Practice-Sha256",sha);
        try{try(OutputStream out=c.getOutputStream();InputStream in=Files.newInputStream(file)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}
            int code=c.getResponseCode();
            if(code==400)throw new RejectedPartException("local lab HTTP 400");
            if(code!=200)throw new IOException("local lab HTTP "+code);
            String response;try(BufferedReader in=new BufferedReader(new InputStreamReader(c.getInputStream(),StandardCharsets.UTF_8))){response=in.readLine();}
            if(!sha.equals(response))throw new IOException("local acknowledgement mismatch");
            Files.write(ack,(sha+"\n").getBytes(StandardCharsets.UTF_8),StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING);status="local lab acknowledged "+file.getFileName();
            return true;
        }finally{c.disconnect();}
    }
    public void close(){closing=true;worker.interrupt();try{worker.join(1000);}catch(InterruptedException e){Thread.currentThread().interrupt();}}
}
