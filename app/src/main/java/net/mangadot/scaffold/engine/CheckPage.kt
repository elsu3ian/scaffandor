package net.mangadot.scaffold.engine

/**
 * Cloudflare's "Verify you are human" check looks at whether the browser it runs in is as it was made.
 * The app's own page scripts replace a few of the browser's functions, so on a check they stay out: a
 * check that finds them takes the visitor for a bot and asks again and again.
 */
object CheckPage {

    /**
     * Defines onCheckPage(window) inside a page script. The check stands in for the site at the site's
     * own address, so its status tells it apart: 403, or 503 on older ones. Its frames are Cloudflare's
     * own or blank ones, and a blank frame goes by the page it's in. Scripts take their bridge out of
     * sight before asking, since a check can also see what they leave behind.
     */
    const val SCRIPT = """function onCheckPage(w) {
      try {
        var at = w.location, host = (at.hostname || '').toLowerCase(), path = at.pathname || '';
        if (host === 'challenges.cloudflare.com' || host.endsWith('.challenges.cloudflare.com') ||
            path.indexOf('/cdn-cgi/challenge-platform/') === 0 || path.indexOf('/cdn-cgi/turnstile/') === 0) return true;
        if (!/^https?:$/.test(at.protocol)) return w.parent !== w && onCheckPage(w.parent);
        if (at.search.indexOf('__cf_chl') >= 0) return true;
        var load = w.performance.getEntriesByType('navigation')[0];
        return !!load && (load.responseStatus === 403 || load.responseStatus === 503);
      } catch (e) { return false; }
    }"""
}
