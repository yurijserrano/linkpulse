package br.com.yuriserrano.linkpulse.link.api;

import java.net.URI;
import java.time.Instant;

import br.com.yuriserrano.linkpulse.link.domain.DestinationUrl;
import br.com.yuriserrano.linkpulse.link.messaging.RedirectPublisher;
import br.com.yuriserrano.linkpulse.link.persistence.Link;
import br.com.yuriserrano.linkpulse.link.service.LinkService;
import jakarta.servlet.http.HttpServletRequest;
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

@RestController
public class LinkController {

    private final LinkService links;
    private final RedirectPublisher publisher;
    private final String publicBase;

    public LinkController(LinkService links, RedirectPublisher publisher, @Value("${link.public-base-url}") String baseUrl) {
        this.links = links;
        this.publisher = publisher;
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
    public LinkResponse get(@PathVariable String code, HttpServletRequest request) {
        return response(requireLink(code, request));
    }

    @GetMapping("/r/{code}")
    public ResponseEntity<Void> redirect(@PathVariable String code, HttpServletRequest request) {
        Link link = requireLink(code, request);
        ResponseEntity<Void> redirect = ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(link.getDestinationUrl()))
                .cacheControl(CacheControl.noStore())
                .build();
        if ("GET".equals(request.getMethod())) {
            publisher.submit(link.getCode());
        }
        return redirect;
    }

    private Link requireLink(String code, HttpServletRequest request) {
        // MVC strips literal matrix parameters when binding the decoded path variable.
        if (request.getRequestURI().contains(";") || !code.matches("[a-zA-Z0-9]{8}")) {
            throw new LinkNotFoundException();
        }
        return links.find(code).orElseThrow(LinkNotFoundException::new);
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
