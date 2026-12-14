package com.mica.browser.web;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import android.content.Context;
import android.webkit.WebView;

import com.mica.browser.data.Prefs;

import org.json.JSONObject;

/**
 * 阅读模式：把当前页面里的正文抽出来，铺成一层全屏「阅读版」。
 *
 * <p>关键设计——<b>覆盖层，而不是重写页面</b>。
 * <ol>
 *   <li>在页面里 {@code appendChild} 一个 {@code position:fixed} 的全屏节点，正文复制进去。
 *       原 DOM 一点没动，所以退出时只要 {@code removeChild} 就回到原样：滚动位置、
 *       表单状态、视频进度全都在。</li>
 *   <li>整个过程只有一次 {@code evaluateJavascript} 往返，脚本自己判断「已在阅读模式
 *       → 关闭」还是「没在 → 提取并打开」，所以 Java 侧天然是幂等的 toggle。</li>
 *   <li>正文判定用简化版 readability：文本长度打底，标点数量加成，class/id 命中
 *       article/content/post 加分、comment/nav/related 减分，链接密度过高的整块丢弃。</li>
 * </ol>
 *
 * <p>已知取舍：站点若开了严格 CSP 且禁止内联样式，覆盖层会退化成「能读但不好看」
 * （排版样式表被拦，只有内联的定位/底色生效）。正文提取本身不依赖样式表。
 */
public final class ReadMode {

    /** 覆盖层根节点 id，注入脚本与外部查询都用它。 */
    public static final String ROOT_ID = "__mica_read";

    private ReadMode() {}

    // ---------------------------------------------------------------- 回调

    /** 提取结果。{@code ok=false} 时 reason 说明原因（no-content / too-short / error:xxx）。 */
    public static final class Result {
        public boolean ok;
        /** true 表示这次调用后进入了阅读模式，false 表示退出了。 */
        public boolean entered;
        public String reason = "";
        public String title = "";
        public String site = "";
        public int cjk;
        public int latin;

        public String label() {
            return ReadMath.wordLabel(cjk, latin);
        }

        static Result parse(String raw) {
            Result r = new Result();
            if (raw == null) {
                r.reason = "null";
                return r;
            }
            try {
                // evaluateJavascript 的回调是「JSON 编码后的返回值」；
                // 脚本返回的是 JSON 字符串，所以要解两层
                String inner = new org.json.JSONTokener(raw).nextValue().toString();
                JSONObject o = inner.startsWith("{") ? new JSONObject(inner) : new JSONObject(raw);
                r.ok = o.optBoolean("ok", false);
                r.entered = o.optBoolean("entered", false);
                r.reason = o.optString("reason", "");
                r.title = o.optString("title", "");
                r.site = o.optString("site", "");
                r.cjk = o.optInt("cjk", 0);
                r.latin = o.optInt("latin", 0);
            } catch (Throwable e) {
                r.reason = "parse:" + e.getClass().getSimpleName();
            }
            return r;
        }
    }

    public interface Callback {
        void onResult(Result r);
    }

    // ---------------------------------------------------------------- 开关

    /**
     * 幂等切换：已在阅读模式则关闭，否则提取并打开。
     *
     * @param cb 主线程回调，{@code null} 表示不关心结果
     */
    public static void toggle(Context c, WebView w, Callback cb) {
        if (w == null) {
            if (cb != null) {
                Result r = new Result();
                r.reason = "no-webview";
                cb.onResult(r);
            }
            return;
        }
        String js = buildToggleJs(themeOf(c), Prefs.readFont(c));
        try {
            w.evaluateJavascript(js, cb == null ? null : raw -> cb.onResult(Result.parse(raw)));
        } catch (Throwable e) {
            if (cb != null) {
                Result r = new Result();
                r.reason = "error:" + e.getClass().getSimpleName();
                cb.onResult(r);
            }
        }
    }

    /** Scroll the reader layer, never the document hidden underneath it. */
    public static void turnPage(WebView web, boolean forward, android.webkit.ValueCallback<String> result) {
        web.evaluateJavascript(pageScript(forward), result);
    }

    static String pageScript(boolean forward) {
        return "(function(){var r=document.getElementById('" + ROOT_ID + "');"
                + "if(!r || !r.clientHeight)return false;"
                + "r.scrollTop += " + (forward ? "1" : "-1")
                + " * Math.max(1, Math.floor(r.clientHeight * 0.9));return true;})();";
    }

    /** 字号或主题变了：已经打开的阅读版要立刻跟着变，不用退出重进。 */
    public static void restyle(Context c, WebView w) {
        if (w == null) return;
        int theme = themeOf(c);
        int fs = Prefs.readFont(c);
        String js = "(function(){"
                + "var r=document.getElementById(" + ReadMath.jsString(ROOT_ID) + ");"
                + "if(!r)return '0';"
                + "var st=document.getElementById(" + ReadMath.jsString(ROOT_ID + "_css") + ");"
                + "if(st)st.textContent=" + ReadMath.jsString(ReadMath.css(theme, fs)) + ";"
                + "r.className='mr-" + ReadMath.themeName(theme) + "';"
                // 底色当初是内联写死的，只换样式表不够——浅色主题的深色字会配着旧深底
                + "r.style.background=" + ReadMath.jsString(ReadMath.bgColor(theme)) + ";"
                + "r.style.setProperty('--mrfs'," + ReadMath.pxOf(fs) + "+'px');"
                + "return '1';})();";
        try {
            w.evaluateJavascript(js, null);
        } catch (Throwable e) {
            Logs.w("read", "同步阅读模式字号/配色失败，页面显示可能未更新", e);
        }
    }

    /**
     * 实际注入给页面的阅读版主题。
     *
     * <p>这里要处理一个反色陷阱：网页夜间开了「强制反色」时，整页会被
     * {@code filter:invert(1)} 反一遍，覆盖层也在里面。用户选了深色，反色后
     * 会变成浅底——正好相反。所以这种情况下把主题先取反注入，反完才是用户想看的颜色。
     */
    public static int themeOf(Context c) {
        int want = userTheme(c);
        return willInvert(c) ? ReadMath.invertTheme(want) : want;
    }

    /** 用户在面板里选的主题（高亮显示用，不受反色补偿影响）。 */
    public static int userTheme(Context c) {
        int v = Prefs.readTheme(c);
        if (v >= 0) return v;
        return darkOf(c) ? ReadMath.THEME_DARK : ReadMath.THEME_LIGHT;
    }

    /** 当前设置是否会让页面整体反色（算法暗化不生效时的 CSS 兜底）。 */
    public static boolean willInvert(Context c) {
        return NightMode.active(c) && !NightMode.nativeAvailable(c) && Prefs.nightForceInvert(c);
    }

    static boolean darkOf(Context c) {
        switch (Prefs.theme(c)) {
            case 2:
                return true;
            case 1:
                return false;
            default:
                return NightMode.systemDark(c);
        }
    }

    // ---------------------------------------------------------------- 脚本

    /** 组装提取脚本：CSS/字号/主题由 Java 侧算好注入，JS 里不再重复一份样式逻辑。 */
    static String buildToggleJs(int theme, int fontPercent) {
        return TEMPLATE
                .replace("__CSS__", ReadMath.jsString(ReadMath.css(theme, fontPercent)))
                .replace("__FS__", String.valueOf(ReadMath.pxOf(fontPercent)))
                .replace("__THEME__", ReadMath.jsString(ReadMath.themeName(theme)))
                .replace("__ENGLISH__", String.valueOf(I18n.english()))
                .replace("__TEN_THOUSAND__", ReadMath.jsString(I18n.s(R.string.p34_module_ten_thousand, "{count}")))
                .replace("__READING_LABEL__", ReadMath.jsString(I18n.s(R.string.p34_module_reading_js_label, "{count}", "{minutes}")));
    }

    /**
     * 正文提取 + 渲染脚本。
     *
     * <p>注意：这是从 Java 文本块生成的字符串，里面的正则 {@code \\s} 在 Java 层是
     * 转义写法，落到 JS 里才是 {@code \s}。
     */
    private static final String TEMPLATE = """
            (function(){
              var ID="__mica_read";
              var CSS=__CSS__;
              var FS=__FS__;
              var THEME=__THEME__;
              function out(o){try{return JSON.stringify(o)}catch(e){return '{"ok":false,"reason":"json"}'}}
              var old=document.getElementById(ID);
              if(old){try{old.parentNode.removeChild(old)}catch(e){} return out({ok:true,entered:false});}
              try{
                var body=document.body;
                if(!body) return out({ok:false,reason:"no-body"});
                var GOOD=/(^|[\\s_-])(article|content|post|entry|main|read|markdown|prose|story|detail|text|zhengwen)([\\s_-]|$)/;
                var BAD=/(^|[\\s_-])(comment|comments|share|sharing|related|recommend|advert|advertisement|ads|banner|sidebar|footer|nav|navbar|breadcrumb|social|toolbar|popup|modal|cookie|subscribe|newsletter|reward|qrcode|login|pager|pagination)([\\s_-]|$)/;
                var KILL="script,style,noscript,iframe,frame,form,button,input,select,textarea,nav,aside,footer,header,svg,canvas,object,embed,link,meta,video,audio,template";
                function sigOf(el){var c="",i="";try{c=(el.getAttribute&&el.getAttribute("class"))||""}catch(e){}try{i=el.id||""}catch(e){}return (c+" "+i).toLowerCase();}
                function tlen(el){return (el.textContent||"").replace(/\\s/g,"").length;}
                function score(el){
                  var len=tlen(el);
                  if(len<180) return 0;
                  var t=el.textContent||"";
                  var marks=(t.match(/[，,。．.!！?？;；、]/g)||[]).length;
                  var s=1+marks*0.12+Math.min(len/150,8);
                  var sg=sigOf(el);
                  if(GOOD.test(sg)) s*=1.9;
                  if(BAD.test(sg)) s*=0.12;
                  var linkLen=0,as=el.getElementsByTagName("a");
                  for(var i=0;i<as.length&&i<120;i++) linkLen+=(as[i].textContent||"").length;
                  var d=len?linkLen/len:1;
                  if(d>0.55) return 0;
                  s*=(1-d*0.7);
                  var ps=el.getElementsByTagName("p").length;
                  s+=Math.min(ps*0.4,4);
                  return s;
                }
                function pick(){
                  var best=null,bs=0;
                  var all=body.getElementsByTagName("*");
                  for(var i=0;i<all.length;i++){
                    var el=all[i],tag=el.tagName;
                    if(tag!=="ARTICLE"&&tag!=="MAIN"&&tag!=="SECTION"&&tag!=="DIV"&&tag!=="TD"&&tag!=="PRE"&&tag!=="BLOCKQUOTE") continue;
                    var s=score(el);
                    if(s>bs){bs=s;best=el;}
                  }
                  return best;
                }
                function clean(root){
                  var k=root.querySelectorAll(KILL);
                  for(var i=k.length-1;i>=0;i--){try{k[i].remove()}catch(e){}}
                  var all=root.querySelectorAll("*");
                  for(var i=all.length-1;i>=0;i--){
                    var n=all[i],sg=sigOf(n);
                    if(sg&&BAD.test(sg)){try{n.remove()}catch(e){}}
                  }
                  var imgs=root.querySelectorAll("img");
                  for(var i=imgs.length-1;i>=0;i--){
                    var img=imgs[i];
                    var src=img.getAttribute("data-src")||img.getAttribute("data-original")
                      ||img.getAttribute("data-actualsrc")||img.getAttribute("data-lazy-src")
                      ||img.getAttribute("data-echo")||"";
                    if(src) img.setAttribute("src",src);
                    if(!img.getAttribute("src")){
                      var ss=img.getAttribute("srcset")||img.getAttribute("data-srcset")||"";
                      if(ss){var first=ss.split(",")[0];img.setAttribute("src",first.trim().split(" ")[0]);}
                    }
                    var w=parseInt(img.getAttribute("width")||"0",10);
                    var h=parseInt(img.getAttribute("height")||"0",10);
                    var s2=img.getAttribute("src")||"";
                    if((w&&h&&w<48&&h<48)||/1x1|pixel|spacer|blank\\.gif|transparent/i.test(s2)||!s2){
                      try{img.remove()}catch(e){} continue;
                    }
                    img.removeAttribute("width");img.removeAttribute("height");img.removeAttribute("style");
                  }
                  var blocks=root.querySelectorAll("p,div,section,span,li");
                  for(var i=blocks.length-1;i>=0;i--){
                    var b=blocks[i];
                    if(b.querySelector("img,pre,table,iframe,video,br")) continue;
                    if((b.textContent||"").replace(/\\s/g,"").length<2){try{b.remove()}catch(e){}}
                  }
                  var ps=root.querySelectorAll("p");
                  for(var i=ps.length-1;i>=0;i--){
                    var p=ps[i],tl=(p.textContent||"").length;
                    if(!tl) continue;
                    var ll=0,aa=p.getElementsByTagName("a");
                    for(var j=0;j<aa.length;j++) ll+=(aa[j].textContent||"").length;
                    if(ll/tl>0.85){try{p.remove()}catch(e){}}
                  }
                  // 最后把 class/id/style 全部剥掉：原站的样式表还活着，留着这些属性
                  // 就等于让站点继续给阅读版上色（深色主题下正文会被压成看不见的黑字）。
                  var flat=root.querySelectorAll("*");
                  for(var i=0;i<flat.length;i++){
                    var n=flat[i];
                    n.removeAttribute("class");
                    n.removeAttribute("id");
                    n.removeAttribute("style");
                  }
                }
                function countText(s){
                  var cjk=0,latin=0,inW=false;
                  for(var i=0;i<s.length;i++){
                    var cp=s.charCodeAt(i);
                    var isC=(cp>=0x4E00&&cp<=0x9FFF)||(cp>=0x3400&&cp<=0x4DBF)
                      ||(cp>=0xF900&&cp<=0xFAFF)||(cp>=0x3040&&cp<=0x30FF)||(cp>=0xAC00&&cp<=0xD7AF);
                    if(isC){cjk++;inW=false;}
                    else if(/[A-Za-z0-9]/.test(s.charAt(i))){if(!inW){latin++;inW=true;}}
                    else inW=false;
                  }
                  return [cjk,latin];
                }
                var best=pick();
                if(!best) return out({ok:false,reason:"no-content"});
                var clone=best.cloneNode(true);
                clean(clone);
                var html=clone.innerHTML||"";
                if(tlen(clone)<180) return out({ok:false,reason:"too-short"});
                var cnt=countText(clone.textContent||"");
                var cjk=cnt[0],latin=cnt[1];
                var minutes=Math.max(1,Math.ceil(cjk/400+latin/200));
                var total=cjk+latin;
                var wl=total>=10000&&!__ENGLISH__?__TEN_THOUSAND__.replace('{count}',(total/10000).toFixed(1)):(""+total);
                var site=location.hostname||"";
                var title=(document.title||"").trim();
                var root=document.createElement("div");
                root.id=ID;
                root.className="mr-"+THEME;
                root.setAttribute("style","position:fixed;left:0;right:0;top:0;bottom:0;"
                  +"z-index:2147483647;overflow-y:auto;overflow-x:hidden;"
                  +"-webkit-overflow-scrolling:touch;overscroll-behavior:contain;"
                  +"background:"+(THEME==="dark"?"#14171c":(THEME==="sepia"?"#f6efe1":"#fbfbfd"))+";");
                var bar=document.createElement("div");
                bar.className="mr-bar";
                var sp=document.createElement("span");
                sp.className="mr-sp";
                sp.textContent=(site?site+" · ":"")+__READING_LABEL__.replace('{count}',wl).replace('{minutes}',''+minutes);
                bar.appendChild(sp);
                var doc=document.createElement("div");
                doc.className="mr-doc";
                if(title && !/<h1[\\s>]/i.test(html)){
                  var h1=document.createElement("h1");
                  h1.textContent=title;
                  doc.appendChild(h1);
                }
                doc.insertAdjacentHTML("beforeend",html);
                var st=document.createElement("style");
                st.id=ID+"_css";
                st.textContent=CSS;
                root.appendChild(st);
                root.appendChild(bar);
                root.appendChild(doc);
                (document.body||document.documentElement).appendChild(root);
                return out({ok:true,entered:true,title:title,site:site,cjk:cjk,latin:latin});
              }catch(e){
                return out({ok:false,reason:"error:"+(e&&e.message?e.message:"unknown")});
              }
            })();
            """;
}
