class SlugTest extends Resolver {
    SlugTest(String game,String loader){super(game,loader);}
    public static void main(String[] args)throws Exception{
        var r=new SlugTest("1.20","fabric");
        var a=r.resolve("sodium","");
        var b=r.resolve("AANobbMI","");
        if(!a.equals(b)||!a.id().equals("AANobbMI"))throw new AssertionError();
        for(var other:new SlugTest[]{new SlugTest("1.16","fabric"),new SlugTest("1.20","forge")}){
            other.cache=r.cache;
            try{other.resolve("sodium",a.version());throw new AssertionError();}
            catch(java.io.IOException e){if(!e.getMessage().startsWith("No verified"))throw e;}
        }
        System.out.println("PASS sodium / "+a.id()+" "+a.version()+" and both negative controls");
    }
}
