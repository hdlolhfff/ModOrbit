import java.io.*;
import java.util.zip.GZIPInputStream;

class Hotbar {
    static void verify(byte[] data,String target)throws IOException{
        int targetVersion=PresetVersions.id(target);
        if(targetVersion<0)throw new IOException("Unsupported hotbar version");
        var bytes=new ByteArrayInputStream(data);
        try(var in=new DataInputStream(new BufferedInputStream(data.length>0&&data[0]==31?new GZIPInputStream(bytes):bytes))){
            if(in.readUnsignedByte()!=10)throw new IOException("Expected NBT compound");
            in.readUTF();
            int version=-1;
            for(int type;(type=in.readUnsignedByte())!=0;){
                if(in.readUTF().equals("DataVersion")){
                    if(type!=3||version!=-1)throw new IOException("Invalid DataVersion");
                    version=in.readInt();
                }else skip(in,type,0);
            }
            if(version!=targetVersion)throw new IOException("Hotbar DataVersion "+version+" does not match "+target+" ("+targetVersion+")");
            if(in.read()!=-1)throw new IOException("Trailing hotbar data");
        }
    }
    static void skip(DataInputStream in,int type,int depth)throws IOException{
        if(depth>100)throw new IOException("NBT too deep");
        switch(type){
            case 1,2,3,4,5,6 -> in.skipNBytes(new int[]{0,1,2,4,8,4,8}[type]);
            case 8 -> in.skipNBytes(in.readUnsignedShort());
            case 7,9,11,12 -> {
                int item=type==9?in.readUnsignedByte():0;
                int count=in.readInt();
                if(count<0||count>64000000)throw new IOException("Invalid NBT length");
                if(type==9)for(int i=0;i<count;i++)skip(in,item,depth+1);
                else in.skipNBytes((long)count*(type==7?1:type==11?4:8));
            }
            case 10 -> {
                for(int sub;(sub=in.readUnsignedByte())!=0;){
                    in.skipNBytes(in.readUnsignedShort());skip(in,sub,depth+1);
                }
            }
            default -> throw new IOException("Invalid NBT type");
        }
    }
    public static void main(String[] args)throws Exception{
        verify(java.nio.file.Files.readAllBytes(java.nio.file.Path.of(args[0])),"1.21.11");
        System.out.println("Verified DataVersion 4671");
    }
}
