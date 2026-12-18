package br.com.yuriserrano.linkpulse.link.persistence;

import java.util.Optional;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

public interface LinkRepository extends Repository<Link, String> {

    Optional<Link> findById(String code);

    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO links (code, destination_url) VALUES (:code, :url)
            ON CONFLICT (code) DO NOTHING
            """, nativeQuery = true)
    int insert(String code, String url);
}
