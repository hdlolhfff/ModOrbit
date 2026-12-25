import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import java.io.*;
import static java.nio.charset.StandardCharsets.UTF_8;

class Tests extends Installer{
    static int checks;
    static void check(boolean result,String label){
        if(!result)throw new AssertionError(label);
        checks++;
    }
    interface Action{void run()throws Exception;}
    static void blocked(Action a,String label)throws Exception{
        try{a.run();throw new AssertionError(label);}catch(IOException expected){checks++;}
    }
    Tests(Path dir)throws IOException{
        super(dir,"1.20","fabric",s->{});
        javaVersion="17";loaderVersion="0.16.14";
    }
    Map<String,byte[]> payload=new HashMap<>();
    byte[] download(FileSpec f){return payload.get(f.id());}
    static byte[] jar(String id,String fields,byte[]... nested)throws IOException{
        return versionedJar(id,"1.0.0",fields,nested);
    }
    static byte[] versionedJar(String id,String version,String fields,byte[]... nested)throws IOException{
        var bytes=new ByteArrayOutputStream();
        try(var z=new ZipOutputStream(bytes)){
            String extra=nested.length==0?"":",\"jars\":[{\"file\":\"lib.jar\"}]";
            z.putNextEntry(new ZipEntry("fabric.mod.json"));
            z.write(("{\"schemaVersion\":1,\"id\":\""+id+"\",\"version\":\""+version+"\""+fields+extra+"}").getBytes(UTF_8));
            if(nested.length>0){z.putNextEntry(new ZipEntry("lib.jar"));z.write(nested[0]);}
        }
        return bytes.toByteArray();
    }
    void offer(String id,byte[] bytes,Need... deps)throws Exception{
        files.put(id,new FileSpec(id,"r1",id+".jar","",digest(bytes,128),List.of(deps),List.of()));
        payload.put(id,bytes);
    }
    static void fixture(Path base,String name,byte[] old,byte[] other,byte[] candidate,boolean pass)throws Exception{
        Path dir=Files.createDirectory(base.resolve(name));
        Path mods=Files.createDirectory(dir.resolve("mods"));
        if(old!=null)Files.write(mods.resolve("old.jar"),old);
        try(Tests t=new Tests(dir)){
            if(other!=null)t.offer("other",other);
            t.offer("candidate",candidate);t.prepare();t.install();
            check(Files.exists(mods.resolve("candidate.jar"))==pass,name+" "+t.failed);
            if(old!=null)check(Arrays.equals(old,Files.readAllBytes(mods.resolve("old.jar"))),name+" preserved");
        }
    }
    static byte[] nbt(int v)throws Exception{
        var b=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(b)){
            out.writeByte(10);out.writeUTF("");out.writeByte(3);out.writeUTF("DataVersion");out.writeInt(v);out.writeByte(0);
        }
        return b.toByteArray();
    }
    static void range(String rule,String pos,String neg){
        check(accepts(new Json(rule),pos),rule+" "+pos);
        check(!accepts(new Json(rule),neg),rule+" "+neg);
    }
    public static void main(String[] args)throws Exception{
        Path base=Files.createTempDirectory("modorbit-test-");
        try{
            range("^0.2.3","0.3.0","1.0.0");
            range("^0.0.3","0.0.4","0.0.2");
            range("~1.18","1.18.2","1.19");
            range("1.20.x","1.20.4","1.21.0");
            range("1.*","1.18.2","2.0");
            range(">=1.0.0-beta.2","1.0.0-beta.10","1.0.0-alpha");
            range(">=1.20- <1.20.1-","1.20-alpha.1","1.20.1-beta");
            range(">=1.20","1.20+build","1.20-rc.1");
            check(accepts(Json.parse("[\"1.19\",\"1.20\"]"),"1.20"),"OR");
            check(!accepts(new Json("???"),"1.20"),"unknown range");
            for(String loader:List.of("forge","neoforge","quilt"))
                blocked(()->new Installer(base,"1.20",loader,s->{}),"unsupported "+loader);
            var old=jar("lib","");
            var bad=jar("app",",\"depends\":{\"lib\":\">=2\"}");
            var ok=jar("app",",\"depends\":{\"lib\":\">=1\"}");
            try(var t=new Tests(Files.createDirectory(base.resolve("fallback"))){
                FileSpec candidate(String id,String pin,boolean checkPins)throws IOException{
                    try{
                        payload.put(id,ok);
                        return new FileSpec(id,"older","older.jar","",digest(ok,128),List.of(),List.of());
                    }catch(Exception e){throw new IOException(e);}
                }
            }){
                t.aliases.put("app","app");t.offer("lib",old);t.offer("app",bad);
                t.prepare();t.install();
                check(Files.exists(t.mods.resolve("older.jar"))&&!Files.exists(t.mods.resolve("app.jar")),"manifest-compatible fallback");
            }
            fixture(base,"existing-old",old,null,bad,false);
            fixture(base,"staged-old",null,old,bad,false);
            fixture(base,"existing-valid",old,null,ok,true);
            fixture(base,"staged-valid",null,old,ok,true);
            fixture(base,"missing",null,null,ok,false);
            fixture(base,"duplicate",old,null,old,false);
            fixture(base,"java",null,null,jar("app",",\"depends\":{\"java\":\">=21\"}"),false);
            fixture(base,"loader",null,null,jar("app",",\"depends\":{\"fabricloader\":\">=0.17\"}"),false);
            var server=jar("lib",",\"environment\":\"server\"");
            fixture(base,"server",null,null,server,false);
            fixture(base,"server-provider",server,null,ok,false);
            for(String type:List.of("breaks","conflicts")){
                byte[] conflict=jar("app",",\""+type+"\":{\"lib\":\"<2\"}");
                fixture(base,type+"-old",old,null,conflict,false);
                fixture(base,type+"-reverse",conflict,null,old,false);
                fixture(base,type+"-staged",null,old,conflict,false);
                fixture(base,type+"-reverse-staged",null,conflict,old,false);
                fixture(base,type+"-unknown",old,null,jar("app",",\""+type+"\":{\"lib\":\"???\"}"),false);
                fixture(base,type+"-nested",old,null,jar("outer","",conflict),false);
                fixture(base,type+"-existing-nested",jar("outer","",conflict),null,old,false);
            }
            fixture(base,"nested-ok",old,null,jar("outer","",jar("middle","",ok)),true);
            fixture(base,"nested-deep",old,null,jar("outer","",jar("middle","",bad)),false);
            fixture(base,"nested-provider",null,null,jar("outer",",\"depends\":{\"lib\":\"1.x\"}",old),true);
            fixture(base,"nested-server",null,null,jar("outer",",\"depends\":{\"lib\":\"*\"}",server),false);
            fixture(base,"nested-corrupt",null,null,jar("outer","",new byte[]{1}),false);
            Path temp=Files.createDirectory(base.resolve("disabled")),mods=Files.createDirectory(temp.resolve("mods"));
            Path disabled=Files.write(mods.resolve("some-lib.jar.disabled"),jar("some-lib",""));
            byte[] before=Files.readAllBytes(disabled);
            try(var t=new Tests(temp)){
                t.offer("app",jar("app",",\"depends\":{\"some-lib\":\"*\"}"));t.prepare();
                check(t.files.isEmpty(),"disabled provider");
            }
            try(var t=new Tests(temp)){
                t.offer("some-lib",before);t.prepare();t.install();
                check(Arrays.equals(Files.readAllBytes(disabled),before)&&Files.exists(mods.resolve("some-lib.jar")),"separate active");
                blocked(t::install,"target drift");
            }
            try(var t=new Tests(temp)){
                t.offer("some-lib",jar("other",""));
                t.offer("bad",old);t.payload.put("bad",bad);
                t.offer("wrong",ok,new Need("bad",""));
                t.offer("missing",old,new Need("none",""));
                t.prepare();
                check(t.files.isEmpty()&&t.failed.size()==4,"collision hash dependencies "+t.failed);
            }
            try(var t=new Tests(temp)){
                t.offer("some-lib",before);t.offer("addon",jar("addon",""),new Need("some-lib","r1"));
                t.prepare();t.install();
                check(t.reused.contains("some-lib")&&Files.exists(mods.resolve("addon.jar")),"reuse verified active requirement");
            }
            blocked(()->publish(disabled,bad),"atomic collision");
            check(Arrays.equals(before,Files.readAllBytes(disabled)),"collision unchanged");
            Path src=Files.write(base.resolve("sample.nbt"),nbt(4671));
            blocked(()->hotbar(src,temp,"1.20"),"older game");
            blocked(()->Hotbar.verify(nbt(42),"1.21.11"),"wrong data version");
            hotbar(src,temp,"1.21.11");
            Path dest=temp.resolve("hotbar.nbt");
            check(Files.mismatch(src,dest)==-1,"import");
            Files.write(dest,nbt(123));
            hotbar(src,temp,"1.21.11");
            check(Arrays.equals(nbt(123),Files.readAllBytes(dest)),"preserved hotbar");
            try(var paths=Files.list(temp)){check(paths.filter(p->p.getFileName().toString().startsWith("hotbar-")).count()==2,"candidate and backup");}
            {
                var t=new Resolver("1.20","fabric");
                String data="{\"id\":\"ABC12345\",\"slug\":\"demo\"}";
                for(String key:List.of("ABC12345","demo"))t.cache.put(MR+"project/"+key,data);
                t.cache.put(MR+"project/ABC12345/version","[{\"id\":\"release\",\"project_id\":\"ABC12345\",\"game_versions\":[\"1.20\"],\"loaders\":[\"fabric\"],\"files\":[{\"filename\":\"a.jar\",\"hashes\":{\"sha512\":\""+"a".repeat(128)+"\"}}]}]");
                check(t.resolve("demo","").equals(t.resolve("ABC12345","")),"slug and canonical");
                blocked(()->t.resolve("demo","wrong"),"wrong pin");
                t.add("ABC12345","wrong");
                t.add("ABC12345","");
                check(t.files.get("ABC12345").version().equals("release")&&!t.failed.containsKey("ABC12345"),"failed pin cannot poison root");
                String baseRelease=t.cache.get(MR+"project/ABC12345/version");
                String parent=baseRelease.substring(1,baseRelease.length()-1).replace("ABC12345","PARENT01")
                    .replace("\"files\"", "\"dependencies\":[{\"dependency_type\":\"required\",\"project_id\":\"ABC12345\",\"version_id\":\"wrong\"}],\"files\"");
                t.cache.put(MR+"project/PARENT01",data.replace("ABC12345","PARENT01"));
                t.cache.put(MR+"project/PARENT01/version","["+parent+"]");
                blocked(()->t.resolve("PARENT01",""),"never substitute a pin");
                t.cache.put(MR+"project/PARENT01/version","["+parent+","+parent.replace("release","older").replace("wrong","release")+"]");
                check(t.resolve("PARENT01","").version().equals("older"),"exact compatible parent fallback");
                for(String[] pair:new String[][]{{"1.20.1","fabric"},{"1.20","forge"}}){
                    var r=new Resolver(pair[0],pair[1]);r.cache=t.cache;
                    blocked(()->r.resolve("demo",""),"wrong loader or game");
                }
            }
            var ids=inventory().stream().map(Resolver::id).toList();
            check(new HashSet<>(ids).size()==31&&ids.containsAll(List.of("OhduvhIc","rIC2XJV4","bEpr0Arc"))
                &&Collections.disjoint(ids,List.of("AANobbMI","P7dR8mSH","EsAfCjCV")),"independent imports only");
            Path isolated=Files.createDirectory(base.resolve("catalog"));
            Path active=Files.createDirectory(isolated.resolve("mods"));
            byte[] api=jar("fabric-api","");
            String hash=digest(api,128);
            Files.write(active.resolve("api.jar.disabled"),api);
            try(var t=new Installer(isolated,"1.20","fabric",s->{})){
                check(t.candidateName("P7dR8mSH","api.jar",hash)==null,"disabled bundle dependency");
                blocked(()->t.download(new FileSpec("P7dR8mSH","v","api.jar","",hash,List.of(),List.of())),"no bundle download");
            }
            Files.write(active.resolve("renamed.jar"),api);
            try(var t=new Installer(isolated,"1.20","fabric",s->{})){
                check("renamed.jar".equals(t.candidateName("P7dR8mSH","api.jar",hash)),"reuse active bundle by hash");
                check(t.candidateName("P7dR8mSH","api.jar","a".repeat(128))==null,"wrong bundle hash");
            }
            check(inventory().size()==31&&inventory().stream().allMatch(m->CATEGORIES.contains(m.str("category"))&&!m.str("filename").endsWith(".disabled")),"inventory");
            check(Json.parse("\uFEFF{\"id\":\"sample\"}").str("id").equals("sample"),"UTF-8 BOM");
            check(OneClient.usesClusterMods("0.15.0")&&!OneClient.usesClusterMods("0.9.0"),"OneClient mods layout");
            check(Target.isSupportedGame("26.4.1")&&!Target.isSupportedGame("1.8.9"),"supported releases");
            Target target=Target.open(Path.of("fixtures/gui-1.20"));
            check(target.game().equals("1.20")&&target.loader().equals("fabric")&&target.javaVersion().equals("17.0.10"),"Prism");
            Path home=base.toRealPath();
            check(OneClient.config("Mac OS X",home,"ignore").equals(home.resolve("Library/Application Support/Polyfrost/OneClient")),"macOS OneClient");
            check(OneClient.config("Windows 11",home,home.resolve("roaming").toString()).equals(home.resolve("roaming/Polyfrost/OneClient")),"Windows APPDATA");
            check(OneClient.config("Windows 10",home,null).equals(home.resolve("AppData/Roaming/Polyfrost/OneClient")),"Windows fallback");
            for(String sep:List.of("\n","\r\n")){
                Path folder=Files.createTempDirectory(home,"options");
                Path options=folder.resolve("options.txt");
                String content=String.join(sep,"version:5141","maxFps:100","key_jump:key.keyboard.space","soundDevice:Default","preferDXGIPresent:false","macFullscreenMenuVisibility:true","custom:a:b","");
                Files.writeString(options,content);
                check(GameOptions.destination(Target.open(folder)).equals(options),"standalone options");
                var editor=GameOptions.open(options);
                var imported=editor.merge("version:1\nmaxFps:144\npreferDXGIPresent:true\nmacFullscreenMenuVisibility:false\nsoundDevice:Other\nmissing:1",true);
                check(imported.contents().equals(content.replace("maxFps:100","maxFps:144")),"preserve device, version and newline");
                var manual=editor.merge(imported.contents().replace("custom:a:b","custom:a:c"),false);
                blocked(()->editor.merge("oops",false),"invalid format");
                blocked(()->editor.merge(content.replace("5141","1"),false),"version protected");
                Path backup=editor.save(manual);
                check(Files.readString(backup).equals(content)&&Files.readString(options).equals(manual.contents()),"save and backup");
                blocked(()->editor.save(imported),"stale options");
            }
            UpdateTests.run(base);
            System.out.println("PASS "+checks+" checks");
        }finally{
            try(var paths=Files.walk(base)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}
        }
    }
}
