package br.com.yuriserrano.linkpulse.link.service;

import java.util.Optional;

import br.com.yuriserrano.linkpulse.link.domain.DestinationUrl;
import br.com.yuriserrano.linkpulse.link.persistence.Link;
import br.com.yuriserrano.linkpulse.link.persistence.LinkRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LinkService {

    private static final int MAX_ATTEMPTS = 5;
    private final LinkRepository links;
    private final ShortCodeGenerator codes;

    public LinkService(LinkRepository links, ShortCodeGenerator codes) {
        this.links = links;
        this.codes = codes;
    }

    @Transactional
    public Link create(String url) {
        DestinationUrl destination = new DestinationUrl(url);
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String code = codes.generate();
            if (links.insert(code, destination.value()) == 1) {
                return links.findById(code).orElseThrow();
            }
        }
        throw new CodeAllocationException();
    }

    public Optional<Link> find(String code) {
        return links.findById(code);
    }
}
