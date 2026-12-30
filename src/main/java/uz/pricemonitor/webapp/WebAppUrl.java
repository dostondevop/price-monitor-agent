package uz.pricemonitor.webapp;

import org.springframework.stereotype.Component;

import java.util.Optional;

/** The Mini App's current public https address (fixed from config, or the quick tunnel's, which changes on restart). */
@Component
public class WebAppUrl {
    private volatile String url;

    public Optional<String> get() { return Optional.ofNullable(url); }

    void set(String url) { this.url = url; }
}
