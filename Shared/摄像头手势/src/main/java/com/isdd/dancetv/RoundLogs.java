package com.isdd.dancetv;

import java.io.*;
import java.util.Arrays;

final class RoundLogs {
    static void write(File file,String data)throws IOException{
        File tmp=new File(file.getParentFile(),file.getName()+".tmp");
        try(FileOutputStream out=new FileOutputStream(tmp)){
            out.write(data.getBytes("UTF-8"));
        }
        if(tmp.renameTo(file))return;
        // Some storage providers cannot rename over an existing destination.
        File prior=new File(file.getParentFile(),file.getName()+".bak");
        if(!file.isFile()||!file.renameTo(prior))throw new IOException("Cannot replace "+file);
        if(!tmp.renameTo(file)){
            prior.renameTo(file);
            throw new IOException("Cannot commit "+file);
        }
        prior.delete();
    }
    static File[] records(File dir){
        return dir.listFiles((parent,name)->name.matches("[0-9]{13}_[0-9a-f-]{36}[.]txt"));
    }
    static synchronized void save(File base,String id,String data)throws IOException{
        File dir=new File(base,"judge_history");
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Cannot create "+dir);
        write(new File(dir,id+".txt"),data);
        File[] files=records(dir);
        if(files!=null&&files.length>10){
            Arrays.sort(files);
            for(int i=0;i<files.length-10;i++)if(!files[i].delete())throw new IOException("Cannot rotate log");
        }
        write(new File(base,"jdtv_judgelog.txt"),data);
    }
    static synchronized void clear(File base){
        PoseLog.rotate(new File(base,"judge_history"),0);
        File[] files=records(new File(base,"judge_history"));
        if(files!=null)for(File f:files)f.delete();
        new File(base,"jdtv_judgelog.txt").delete();
    }
}
