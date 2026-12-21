import java.nio.file.*;
class Legacy extends Installer{
    Legacy(Path root,String game)throws Exception{super(root,game,"fabric",System.out::println);loaderVersion="0.16.14";javaVersion="17";}
    public static void main(String[] args)throws Exception{
        for(String v:new String[]{"1.16.5","1.18.2","1.18.2"}){
            Path temp=Files.createTempDirectory("legacy");
            try(var r=new Legacy(temp,v)){
                String url=GH+"cabaletta/baritone/releases?per_page=100";
                if(v.equals("1.18.2")&&tested){
                    String only=r.read(GH+"cabaletta/baritone/releases/tags/v1.8.3");
                    r.cache.put(url,"["+only+"]");
                }
                r.add("baritone","");r.prepare();System.out.println(r.failed);
                var f=r.files.get("baritone");
                if(f==null||!f.name().contains("standalone-fabric-")||f.hash().length()!=40)throw new AssertionError();
                r.install();
                if(!digest(Files.readAllBytes(r.mods.resolve(f.name())),40).equals(f.hash()))throw new AssertionError();
                System.out.println("PASS "+v+" "+f.version()+" "+f.hash());
                Files.delete(r.mods.resolve(f.name()));Files.delete(r.mods);
                if(v.equals("1.18.2"))tested=true;
            }finally{Files.delete(temp);}
        }
    }
    static boolean tested;
}
