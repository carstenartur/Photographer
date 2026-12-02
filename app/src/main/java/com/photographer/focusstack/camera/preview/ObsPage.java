package com.photographer.focusstack.camera.preview;

import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.util.HtmlUtils;

import java.util.Map;

@Controller
public class ObsPage {
    @GetMapping("/obs")
    public String page() { return "forward:/index.html"; }

    @GetMapping("/obs/session") @ResponseBody
    public Map<String,String> session(CsrfToken csrf) {
        return Map.of("header", csrf.getHeaderName(), "token", csrf.getToken());
    }

    @GetMapping(value="/obs/login", produces=MediaType.TEXT_HTML_VALUE) @ResponseBody
    public String login(CsrfToken csrf, @RequestParam(required=false) String error) {
        return """
                <!doctype html><html lang="en"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Sign in to Photographer preview</title></head>
                <body><main><h1>Photographer preview</h1>
                <p>Sign in with your local Photographer account.</p>%s
                <form method="post" action="/obs/login">
                  <input type="hidden" name="_csrf" value="%s">
                  <p><label>Username <input name="username" autocomplete="username" required autofocus></label></p>
                  <p><label>Password <input type="password" name="password" autocomplete="current-password" required></label></p>
                  <button type="submit">Sign in</button>
                </form></main></body></html>
                """.formatted(error == null ? "" : "<p role=\"alert\">Sign-in failed.</p>",
                HtmlUtils.htmlEscape(csrf.getToken()));
    }
}
