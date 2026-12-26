package dev.wristgit;

import java.io.*;
import java.net.*;
import org.json.*;

final class GitHub {
    static final class Unauthorized extends IOException {
        Unauthorized() { super("凭据无效或已过期"); }
    }
    static JSONObject get(String path, String token) throws Exception {
        return request("https://api.github.com"+path, token, null);
    }
    static JSONObject post(String endpoint, String form) throws Exception {
        return request("https://github.com/login/"+endpoint, "", form);
    }
    private static JSONObject request(String url, String token, String form) throws Exception {
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setConnectTimeout(9000);
        c.setReadTimeout(12000);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setRequestProperty("User-Agent","WristGit/0.2.1");
        c.setRequestProperty("Accept","application/json");
        if(!token.isEmpty()) c.setRequestProperty("Authorization","Bearer "+token);
        try {
            if(form!=null){
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");
                try(OutputStream out=c.getOutputStream()){out.write(form.getBytes("UTF-8"));}
            }
            int code=c.getResponseCode();
            if(code==401) throw new Unauthorized();
            if(code!=200)throw new IOException(code==403||code==429?"访问受限，请稍后再试":"GitHub HTTP "+code);
            try(BufferedReader in=new BufferedReader(new InputStreamReader(c.getInputStream(),"UTF-8"))){
                StringBuilder b=new StringBuilder(); String line;
                while((line=in.readLine())!=null)b.append(line);
                return new JSONObject(b.toString());
            }
        } finally { c.disconnect(); }
    }
}
