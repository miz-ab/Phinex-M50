package com.phinix.middleware.portal;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/portal-test-mappings")
public class PortalTestMappingController {
    private final PortalOrderService service;
    public PortalTestMappingController(PortalOrderService service) { this.service = service; }
    @PutMapping("/{cmsTestId}")
    public PortalOrderService.Mapping configure(@PathVariable String cmsTestId,
                                                @RequestBody PortalOrderService.Mapping mapping) {
        return service.configure(cmsTestId, mapping);
    }
}
