package com.sahared.ipam.pool;

import com.sahared.ipam.cidr.Ipv4Cidr;
import com.sahared.ipam.web.ApiException;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PoolService {

    private final PoolRepository poolRepository;

    public PoolService(PoolRepository poolRepository) {
        this.poolRepository = poolRepository;
    }

    @Transactional
    public Pool create(CreatePoolRequest request) {
        Ipv4Cidr cidr = Ipv4Cidr.parse(request.cidr());
        String normalized = cidr.toString();
        int cooldown = request.cooldownSeconds() == null ? 0 : request.cooldownSeconds();

        UUID parentId = request.parentId();
        if (parentId != null) {
            Pool parent = poolRepository.findById(parentId)
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.NOT_FOUND,
                            "Parent not found",
                            "No pool with id " + parentId));
            Ipv4Cidr parentCidr = Ipv4Cidr.parse(parent.cidr());
            if (!parentCidr.contains(cidr)) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "Child outside parent",
                        "Child CIDR " + normalized + " is not contained in parent "
                                + parent.cidr());
            }
            if (poolRepository.overlapsSiblings(parentId, normalized)) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "Sibling overlap",
                        "Child CIDR " + normalized + " overlaps an existing sibling pool");
            }
        } else if (poolRepository.overlapsSiblings(null, normalized)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Root overlap",
                    "Root CIDR " + normalized + " overlaps an existing root pool");
        }

        try {
            return poolRepository.insert(parentId, normalized, request.name().trim(), cooldown);
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Sibling overlap",
                    "Pool CIDR overlaps an existing sibling (exclusion constraint)",
                    ex);
        }
    }

    public Pool get(UUID id) {
        return poolRepository.findById(id)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "Pool not found",
                        "No pool with id " + id));
    }
}
