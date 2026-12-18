package br.com.yuriserrano.linkpulse.link.api;

import java.net.URI;
import java.time.Instant;

import br.com.yuriserrano.linkpulse.link.domain.DestinationUrl;
import br.com.yuriserrano.linkpulse.link.persistence.Link;
import br.com.yuriserrano.linkpulse.link.service.LinkService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class LinkController {

    private final LinkService links;
    private final String publicBase;

    public LinkController(LinkService links, @Value("${link.public-base-url}") String baseUrl) {
        this.links = links;
        URI base = URI.create(new DestinationUrl(baseUrl).value());
        if (base.getRawQuery() != null || base.getRawFragment() != null) {
            throw new IllegalArgumentException("Public base URL must not include a query or fragment");
        }
        this.publicBase = baseUrl.replaceFirst("/+$", "");
    }

    @PostMapping("/api/v1/links")
    public ResponseEntity<LinkResponse> create(@Valid @RequestBody CreateLinkRequest request) {
        Link link = links.create(request.url());
        URI location = URI.create(publicBase + "/api/v1/links/" + link.getCode());
        return ResponseEntity.created(location).body(response(link));
    }

    @GetMapping("/api/v1/links/{code}")
    public LinkResponse get(@PathVariable String code) {
        return response(requireLink(code));
    }

    @GetMapping("/r/{code}")
    public ResponseEntity<Void> redirect(@PathVariable String code) {
        Link link = requireLink(code);
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(link.getDestinationUrl()))
                .cacheControl(CacheControl.noStore())
                .build();
    }

    private Link requireLink(String code) {
        return links.find(code).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private LinkResponse response(Link link) {
        return new LinkResponse(link.getCode(), link.getDestinationUrl(),
                publicBase + "/r/" + link.getCode(), link.getCreatedAt());
    }

    public record CreateLinkRequest(@NotBlank String url) {
    }

    public record LinkResponse(String code, String url, String shortUrl, Instant createdAt) {
    }
}
