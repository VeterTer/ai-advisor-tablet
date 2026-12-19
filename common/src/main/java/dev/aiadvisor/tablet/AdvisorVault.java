package dev.aiadvisor.tablet;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

final class AdvisorVault {
    private static final SecureRandom RNG=new SecureRandom();
    private final Path root;
    private final boolean externalMasterAllowed;
    AdvisorVault(Path world) {
        String configured=System.getenv("AI_ADVISOR_VAULT");
        Path base=configured==null||configured.isBlank()?Path.of(System.getProperty("user.home"),".ai-advisor-tablet","vault"):Path.of(configured);
        root=base.toAbsolutePath().normalize().resolve(digest(world.toString()));
        externalMasterAllowed=true;
    }
    AdvisorVault(Path scope,Path localBase) {
        root=localBase.toAbsolutePath().normalize().resolve(digest(scope.toString()));
        externalMasterAllowed=false;
    }
    private static String digest(String key) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(UTF_8)));}
        catch(NoSuchAlgorithmException ex){throw new IllegalStateException("Missing SHA-256",ex);}
    }
    private static boolean posix(Path parent) throws IOException {
        return Files.getFileStore(parent).supportsFileAttributeView(PosixFileAttributeView.class);
    }
    private void init() throws IOException {
        Files.createDirectories(root);
        if(Files.isSymbolicLink(root)||!Files.isDirectory(root,NOFOLLOW_LINKS))throw new IOException("Unsafe secret directory");
        if(posix(root))Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));
    }
    private byte[] master() throws IOException {
        String external=externalMasterAllowed?System.getenv("AI_ADVISOR_VAULT_MASTER"):null;
        if(external!=null&&!external.isBlank()) {
            try{
                byte[] key=Base64.getDecoder().decode(external);
                if(key.length==32)return key;
            }catch(IllegalArgumentException ignored){}
            throw new IOException("Invalid external vault master");
        }
        init();
        Path file=root.resolve("master.key");
        if(!Files.exists(file,NOFOLLOW_LINKS)) {
            byte[] created=new byte[32];RNG.nextBytes(created);
            try {
                if(posix(root))Files.createFile(file,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                else Files.createFile(file);
                Files.write(file,created,StandardOpenOption.WRITE);
            }finally{Arrays.fill(created,(byte)0);}
        }
        if(!Files.isRegularFile(file,NOFOLLOW_LINKS))throw new IOException("Invalid secret master");
        if(posix(root))Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));
        byte[] key=Files.readAllBytes(file);
        if(key.length!=32){Arrays.fill(key,(byte)0);throw new IOException("Invalid secret master");}
        return key;
    }
    private static String scope(UUID owner,String provider,String exact) { return owner+"\n"+provider+"\n"+exact; }
    private Path secret(String scope) {return root.resolve(digest(scope)+".enc");}
    private byte[] crypt(int mode,String scope,byte[] nonce,byte[] data)throws IOException {
        byte[] master=master();
        try{
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode,new SecretKeySpec(master,"AES"),new GCMParameterSpec(128,nonce));
            c.updateAAD(scope.getBytes(UTF_8));
            return c.doFinal(data);
        }catch(GeneralSecurityException ex){throw new IOException("Advisor credential could not be opened",ex);}
        finally {Arrays.fill(master,(byte)0);}
    }
    synchronized String read(UUID owner,String provider,String exact)throws IOException {
        String scope=scope(owner,provider,exact);
        Path file=secret(scope);
        if(!Files.exists(file,NOFOLLOW_LINKS))return "";
        if(!Files.isRegularFile(file,NOFOLLOW_LINKS)||Files.size(file)>8192)throw new IOException("Invalid credential");
        byte[] payload=Base64.getDecoder().decode(Files.readString(file,UTF_8));
        if(payload.length<29||payload[0]!=1)throw new IOException("Invalid credential");
        byte[] data=crypt(Cipher.DECRYPT_MODE,scope,Arrays.copyOfRange(payload,1,13),Arrays.copyOfRange(payload,13,payload.length));
        try{return new String(data,UTF_8);}finally{Arrays.fill(data,(byte)0);}
    }
    synchronized void put(UUID owner,String provider,String exact,String value)throws IOException {
        init();
        String scope=scope(owner,provider,exact);
        byte[] nonce=new byte[12];RNG.nextBytes(nonce);
        byte[] clear=value.getBytes(UTF_8);
        try{
            byte[] data=crypt(Cipher.ENCRYPT_MODE,scope,nonce,clear);
            byte[] all=new byte[13+data.length];all[0]=1;
            System.arraycopy(nonce,0,all,1,12);System.arraycopy(data,0,all,13,data.length);
            Path file=secret(scope);
            AdvisorRuntime.atomic(file,Base64.getEncoder().encodeToString(all));
            if(posix(root))Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));
        }finally {Arrays.fill(clear,(byte)0);}
    }
    synchronized void remove(UUID owner,String provider,String exact)throws IOException {
        Files.deleteIfExists(secret(scope(owner,provider,exact)));
    }
}
