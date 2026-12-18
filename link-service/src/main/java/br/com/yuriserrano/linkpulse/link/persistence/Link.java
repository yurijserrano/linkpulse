package br.com.yuriserrano.linkpulse.link.persistence;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "links")
public class Link {

    @Id
    @Column(length = 8)
    private String code;

    @Column(name = "destination_url", nullable = false, length = 2048)
    private String destinationUrl;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Link() {
    }

    public String getCode() {
        return code;
    }

    public String getDestinationUrl() {
        return destinationUrl;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
