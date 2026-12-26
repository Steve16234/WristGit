package dev.wristgit;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    final ExecutorService pool = Executors.newFixedThreadPool(2);
    volatile int version;
    int home, tab;
    Session session;
    Future<?> auth;
    String repo, query = "";
    LinearLayout list;
    float startX, startY;
    static final int GREEN=0xff71e5ae, WHITE=0xfff0f5fa, GRAY=0xffacb7c5;
    int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    public void onCreate(Bundle b){super.onCreate(b); session=new Session(getSharedPreferences("session",0)); render();}
    protected void onDestroy(){version++; pool.shutdownNow(); super.onDestroy();}
    public void onBackPressed(){
        if(auth!=null){render();}
        else if(repo!=null){repo=null; render();}
        else if(home!=0){home=0; render();}
        else super.onBackPressed();
    }
    public boolean dispatchTouchEvent(MotionEvent e){
        if(e.getActionMasked()==0){startX=e.getX(); startY=e.getY();}
        float dx=e.getX()-startX;
        if(e.getActionMasked()==1 && Math.abs(dx)>dp(42) && Math.abs(dx)>2*Math.abs(e.getY()-startY)){
            MotionEvent cancel=MotionEvent.obtain(e);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel); cancel.recycle();
            int next=(repo==null?home:tab)+(dx<0?1:-1);
            if(next>=0 && next<3) select(next);
            else if(next<0 && repo!=null) onBackPressed();
            return true;
        }
        return super.dispatchTouchEvent(e);
    }
    void select(int i){if(repo==null)home=i;else tab=i; render();}
    GradientDrawable bg(int color){
        GradientDrawable d=new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(16)); return d;
    }
    TextView label(String s,int size,int color){
        TextView t=new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        t.setGravity(Gravity.CENTER); t.setPadding(0,dp(4),0,dp(4)); return t;
    }
    void card(String title,String caption,Runnable action){
        LinearLayout c=new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL); c.setBackground(bg(0xff171e26));
        c.setPadding(dp(10),dp(6),dp(10),dp(6)); c.setMinimumHeight(dp(44));
        TextView t=label(title,15,WHITE); t.setGravity(Gravity.START); c.addView(t);
        if(!caption.isEmpty()){
            TextView sub=label(caption,12,GRAY); sub.setGravity(Gravity.START); c.addView(sub);
        }
        if(action!=null)c.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.topMargin=dp(5); list.addView(c,p);
    }
    void render(){
        resetAuth();
        ScrollView scroll=new ScrollView(this);
        scroll.setBackgroundColor(0xff040608);
        list=new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
        int w=getResources().getDisplayMetrics().widthPixels;
        boolean round=android.os.Build.VERSION.SDK_INT>=23 && getResources().getConfiguration().isScreenRound();
        int x=round?w/10:dp(7), y=round?w/6:dp(6);
        list.setPadding(x,y,x,y); scroll.addView(list); setContentView(scroll);
        TextView title=label(repo==null?"腕上 Git":"‹  "+repo,15,GREEN);
        if(repo!=null)title.setOnClickListener(v->onBackPressed());
        list.addView(title);
        LinearLayout bar=new LinearLayout(this); list.addView(bar);
        String[] names=repo==null?new String[]{"发现","搜索","我的"}:new String[]{"概览","Issue","PR"};
        for(int i=0;i<3;i++){
            final int index=i;
            boolean active=(repo==null?home:tab)==i;
            TextView t=label(names[i],13,active?GREEN:GRAY);
            if(active)t.setBackground(bg(0xff10372e));
            t.setOnClickListener(v->select(index));
            bar.addView(t,new LinearLayout.LayoutParams(0,dp(38),1));
        }
        if(repo!=null){
            String name=repo;
            if(tab==0){
                boolean saved=getPreferences(0).contains(name);
                card(saved?"★  取消收藏":"☆  收藏到手表","",()->{
                    if(saved)getPreferences(0).edit().remove(name).apply();
                    else getPreferences(0).edit().putBoolean(name,true).apply();
                    render();
                });
                fetch("/repos/"+name);
            } else fetch("/search/issues?q=repo:"+name+"+is:open+is:"+(tab==1?"issue":"pr")+"&sort=updated&per_page=10");
        } else if(home==2){
            account();
            list.addView(label("本地收藏",13,GREEN));
            for(String key:getPreferences(0).getAll().keySet()) card(key,"",()->open(key));
            if(getPreferences(0).getAll().isEmpty()) list.addView(label("在仓库概览页添加收藏",13,GRAY));
        } else if(home==1){
            EditText input=new EditText(this);
            input.setSingleLine(); input.setHint("仓库名或关键词"); input.setText(query);
            input.setTextSize(14); input.setImeOptions(3); list.addView(input);
            Runnable search=()->{query=input.getText().toString().trim(); render();};
            input.setOnEditorActionListener((v,id,e)->{search.run();return true;});
            card("搜索仓库","",search);
            if(!query.isEmpty())try{fetch("/search/repositories?per_page=10&q="+URLEncoder.encode(query,"UTF-8"));}
            catch(UnsupportedEncodingException impossible){throw new AssertionError(impossible);}
        } else fetch("/search/repositories?q=topic:android&sort=stars&per_page=10");
    }
    void open(String name){repo=name;tab=0;render();}
    void fetch(String path){
        int id=version;
        TextView status=label("加载中…",13,GRAY); list.addView(status);
        pool.execute(()->{
            try{
                JSONObject result=GitHub.get(path,session.token);
                runOnUiThread(()->{
                    if(id!=version)return;
                    list.removeView(status);
                    JSONArray rows=result.optJSONArray("items");
                    if(rows==null){showRepo(result,true);return;}
                    if(rows.length()==0)list.addView(label("暂无结果",14,GRAY));
                    for(int i=0;i<rows.length();i++){
                        JSONObject row=rows.optJSONObject(i);
                        if(repo==null)showRepo(row,false);
                        else {
                            String body=row.isNull("body")?"暂无正文":row.optString("body");
                            card("#"+row.optInt("number")+"  "+row.optString("title"),
                                (row.isNull("user")?"已注销用户":row.optJSONObject("user").optString("login"))+" · 点击阅读",
                                ()->new android.app.AlertDialog.Builder(this).setMessage(body).setPositiveButton("关闭",null).show());
                        }
                    }
                });
            }catch(Exception ex){
                String reason=ex instanceof IOException?ex.getMessage():"响应异常";
                runOnUiThread(()->{
                    if(id!=version)return;
                    list.removeView(status);
                    if(ex instanceof GitHub.Unauthorized){session.clear();card("登录已失效","点此重新登录",()->{repo=null;home=2;render();});return;}
                    card("加载失败 · 点击重试",reason==null?"请检查网络":reason,this::render);
                });
            }
        });
    }
    void showRepo(JSONObject r,boolean detail){
        String name=r.optString("full_name");
        String desc=r.isNull("description")?"":r.optString("description");
        if(!detail && desc.length()>65)desc=desc.substring(0,65)+"…";
        card(detail?"★ "+r.optInt("stargazers_count")+"  ·  Fork "+r.optInt("forks_count"):name,
            (detail?"":"★ "+r.optInt("stargazers_count")+"   ")+(r.isNull("language")?"":r.optString("language"))+"\n"+desc,
            detail?null:()->open(name));
    }
    void resetAuth(){
        version++;
        if(auth!=null)auth.cancel(true);
        auth=null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    void account(){
        if(!session.token.isEmpty()){
            card("@"+session.login,session.persistent?"已登录 · 点击查看公开仓库":"临时登录 · 查看公开仓库",()->{
                query="user:"+session.login+" is:public";select(1);
            });
            card("退出登录","清除此设备的登录凭据",()->{session.clear();render();});
        }else{
            card("设备码登录","使用手机授权",()->loginForm(true));
            card("令牌登录","使用个人访问令牌",()->loginForm(false));
        }
    }
    void loginForm(boolean device){
        resetAuth();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        list.removeAllViews();
        card("‹  返回我的","",this::render);
        String configured=getString(R.string.oauth_client_id);
        if(device && !configured.equals("unset")){
            startLogin(true,configured);
            return;
        }
        list.addView(label(device?"输入已开启设备流的 OAuth App Client ID":"仅使用限公开读取的令牌，请勿输入密码",13,GRAY));
        EditText input=new EditText(this);
        input.setSingleLine();
        input.setSaveEnabled(false);
        input.setTextSize(13);
        input.setHint(device?"Client ID":"GitHub Token");
        input.setInputType(device?0x91:0x81);
        if(device)input.setText(getSharedPreferences("config",0).getString("client",""));
        list.addView(input);
        card(device?"获取设备码":"验证并登录","",()->{
            String value=input.getText().toString().trim();
            if(!value.matches(device?"[A-Za-z0-9]{15,30}":"(ghp_|github_pat_)[A-Za-z0-9_]{20,255}")){
                input.setError("请检查输入格式");return;
            }
            input.setText("");
            ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(input.getWindowToken(),0);
            startLogin(device,value);
        });
    }
    void startLogin(boolean device,String value){
        int id=version;
        list.removeAllViews();
        list.addView(label("正在连接 GitHub…",14,GREEN));
        card("取消","",this::render);
        auth=pool.submit(()->{
            try{
                String token=device?authorize(id,value):value;
                if(id!=version)return;
                String name=GitHub.get("/user",token).getString("login");
                runOnUiThread(()->{
                    if(id!=version)return;
                    if(device)getSharedPreferences("config",0).edit().putString("client",value).apply();
                    session.save(name,token);
                    render();
                });
            }catch(Exception e){
                String message=e instanceof LoginError || e instanceof GitHub.Unauthorized?
                    e.getMessage():"连接失败，请检查网络及授权设置";
                runOnUiThread(()->{
                    if(id!=version)return;
                    list.removeAllViews();
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    list.addView(label(message,14,WHITE));
                    card("重试","",()->loginForm(device));
                    card("返回我的","",this::render);
                });
            }
        });
    }
    static class LoginError extends IOException { LoginError(String msg){super(msg);} }
    String authorize(int id,String client)throws Exception{
        String form="client_id="+URLEncoder.encode(client,"UTF-8");
        JSONObject data=GitHub.post("device/code",form);
        if(!data.has("device_code"))throw new LoginError("请检查 Client ID 和设备流设置");
        String code=data.getString("user_code");
        long end=android.os.SystemClock.elapsedRealtime()+1000L*data.getInt("expires_in");
        int interval=Math.max(1,data.optInt("interval",5));
        runOnUiThread(()->{
            if(id!=version)return;
            list.removeAllViews();
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            list.addView(label("手机访问",12,GRAY));
            list.addView(label("github.com/login/device",13,WHITE));
            list.addView(label(code,21,GREEN));
            list.addView(label("核对应用名称并授权\n等待中，请保留此页",12,GRAY));
            card("取消","",this::render);
        });
        form+="&device_code="+URLEncoder.encode(data.getString("device_code"),"UTF-8")
            +"&grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code";
        while(id==version){
            Thread.sleep(interval*1000L);
            if(id!=version || android.os.SystemClock.elapsedRealtime()>=end)break;
            JSONObject result=GitHub.post("oauth/access_token",form);
            if(result.has("access_token"))return result.getString("access_token");
            switch(result.optString("error")){
                case "authorization_pending": break;
                case "slow_down": interval=Math.max(interval+5,result.optInt("interval"));break;
                case "access_denied": throw new LoginError("已拒绝授权");
                case "expired_token": throw new LoginError("设备码已过期");
                default: throw new LoginError("请检查应用设备流配置");
            }
        }
        throw new LoginError("设备码已过期");
    }
}
