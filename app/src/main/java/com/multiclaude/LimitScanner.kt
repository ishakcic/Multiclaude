package com.multiclaude

import java.util.Calendar
import java.util.Locale
import java.util.regex.Pattern

/**
 * Akıllı limit ve oturum algılama:
 * - Yanlış pozitifleri azaltmak için sadece uyarı/toast/banner alanlarını tarar (sohbet gövdesi taranmaz).
 * - TR / EN / DE / FR / ES dillerinde göreceli süre ve saat formatlarını çözer.
 * - Oturum süresi doldu / giriş gerekli / Cloudflare doğrulama ekranlarını algılar.
 */
object LimitScanner {

    /** Sadece sistem uyarı, durum, toast, limit banner ve form çevresini tarayan sıkı JS. */
    const val SCAN_JS = """(function(){try{
var kw=/(limit|quota|reset|resets|try again|tekrar|sıfırlan|yenilen|kullanılabilir|kadar|reached|available|sonra|zurückgesetzt|verfügbar|erneut|stunde|réinitialis|disponible|réessay|heure|restablec|hasta|intenta|hora)/i;
var timeRe=/\b\d{1,2}[:.h]\d{2}\s*(am|pm)?\b|\b\d+\s*(saat|sa|dakika|dk|hours?|hrs?|minutes?|mins?|stunden?|std|minuten?|heures?|horas?|minutos?)\b/i;
var selectors=[
  '[role="alert"]',
  '[role="status"]',
  '[data-testid*="limit" i]',
  '[data-testid*="quota" i]',
  '[data-testid*="rate" i]',
  '[data-testid*="banner" i]',
  '[data-testid*="notice" i]',
  '[class*="toast" i]',
  '[class*="banner" i]',
  '[class*="alert" i]',
  '[class*="limit" i]',
  '[class*="warning" i]',
  'form [aria-live]'
].join(',');
var nodes=document.querySelectorAll(selectors);
for(var i=0;i<nodes.length;i++){
  var el=nodes[i];
  if(!el||el.offsetParent===null)continue;
  if(el.closest('[data-testid*="message" i], .font-claude-message, article, pre, code'))continue;
  var txt=(el.innerText||'').replace(/\s+/g,' ').trim();
  if(!txt||txt.length>380)continue;
  if(kw.test(txt)&&timeRe.test(txt))return txt;
}
return '';
}catch(e){return '';}})()"""

    /** Oturumun çıkış yapıp yapmadığını veya Cloudflare ekranına düşüp düşmediğini algılar. */
    const val AUTH_JS = """(function(){try{
var href=(location.href||'').toLowerCase();
if(href.indexOf('/login')>=0||href.indexOf('/signin')>=0||href.indexOf('challenges.cloudflare')>=0)return '1';
var hasPass=document.querySelector('input[type="password"]');
var hasEmail=document.querySelector('input[type="email"]');
var hasComposer=document.querySelector('[contenteditable="true"], textarea[placeholder]');
if((hasPass||hasEmail)&&!hasComposer)return '1';
var title=(document.title||'').toLowerCase();
if(title.indexOf('just a moment')>=0||title.indexOf('sign in')>=0)return '1';
return '0';
}catch(e){return '0';}})()"""

    private val LIMIT_KEYWORD_PATTERN = Pattern.compile(
        "(limit|quota|reset|resets|try again|tekrar|sıfırlan|yenilen|kullanılabilir|kadar|reached|available|sonra|" +
            "zurückgesetzt|verfügbar|erneut|réinitialis|disponible|réessay|restablec|hasta|intenta)",
        Pattern.CASE_INSENSITIVE
    )

    private val REL_HOURS = Pattern.compile(
        "(\\d{1,2})\\s*(?:saat|sa|hours?|hrs?|stunden?|std|heures?|horas?)\\b",
        Pattern.CASE_INSENSITIVE
    )

    private val REL_MINUTES = Pattern.compile(
        "(\\d{1,3})\\s*(?:dakika|dk|minutes?|mins?|minuten?|minutos?)\\b",
        Pattern.CASE_INSENSITIVE
    )

    private val COMPACT_HM = Pattern.compile(
        "\\b(\\d{1,2})\\s*h\\s*(\\d{1,2})\\s*(?:m|min)?\\b",
        Pattern.CASE_INSENSITIVE
    )

    private val CLOCK_TIME = Pattern.compile(
        "\\b(\\d{1,2})[:.h](\\d{2})\\s*(am|pm)?\\b",
        Pattern.CASE_INSENSITIVE
    )

    /** Verilen uyarı metninden gelecekteki reset zamanını (epoch ms) çıkarır. Bulamazsa 0 döner. */
    fun parseLimitEpoch(text: String, nowMs: Long = System.currentTimeMillis()): Long {
        val t = text.trim()
        if (t.isEmpty()) return 0L
        if (!LIMIT_KEYWORD_PATTERN.matcher(t).find()) return 0L

        // 1) "2h 30m" kompakt biçim
        val compact = COMPACT_HM.matcher(t)
        if (compact.find()) {
            val h = compact.group(1)?.toIntOrNull() ?: 0
            val m = compact.group(2)?.toIntOrNull() ?: 0
            val totalMs = (h * 60L + m) * 60_000L
            if (totalMs in 60_000L..(24L * 3600_000L)) return nowMs + totalMs
        }

        // 2) Göreceli saat / dakika ("2 saat 15 dakika", "3 hours", "45 Minuten", "1 heure 20 minutes", "2 horas")
        var relH = 0
        var relM = 0
        val mh = REL_HOURS.matcher(t)
        if (mh.find()) relH = mh.group(1)?.toIntOrNull() ?: 0
        val mm = REL_MINUTES.matcher(t)
        if (mm.find()) relM = mm.group(1)?.toIntOrNull() ?: 0
        if (relH > 0 || relM > 0) {
            val totalMs = (relH * 60L + relM) * 60_000L
            if (totalMs in 60_000L..(24L * 3600_000L)) return nowMs + totalMs
        }

        // 3) Saat biçimi ("07:40", "7:40 PM", "14.30", "14h30")
        val clk = CLOCK_TIME.matcher(t)
        if (clk.find()) {
            var hh = clk.group(1)?.toIntOrNull() ?: return 0L
            val mmVal = clk.group(2)?.toIntOrNull() ?: return 0L
            val ap = (clk.group(3) ?: "").lowercase(Locale.ROOT)
            if (ap == "pm" && hh < 12) hh += 12
            if (ap == "am" && hh == 12) hh = 0
            if (hh in 0..23 && mmVal in 0..59) {
                val cal = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    set(Calendar.HOUR_OF_DAY, hh)
                    set(Calendar.MINUTE, mmVal)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (cal.timeInMillis <= nowMs) cal.add(Calendar.DAY_OF_YEAR, 1)
                return cal.timeInMillis
            }
        }
        return 0L
    }
}
