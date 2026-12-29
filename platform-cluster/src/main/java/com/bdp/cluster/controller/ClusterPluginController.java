package com.bdp.cluster.controller;

import com.bdp.common.security.RequirePermission;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.plugin.ComponentPluginDescriptor;
import com.bdp.common.spi.plugin.ComponentPluginRegistry;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Comparator;
import java.util.List;

/**
 * Exposes registered built-in and custom component plugin descriptors and JSON Schemas
 * for dynamic cluster form rendering ({@code /api/v1/cluster-plugins}).
 */
@RestController
@RequestMapping("/api/v1/cluster-plugins")
public class ClusterPluginController {

    private final ComponentPluginRegistry pluginRegistry;

    public ClusterPluginController(ComponentPluginRegistry pluginRegistry) {
        this.pluginRegistry = pluginRegistry;
    }

    @RequirePermission("admin:cluster:view")
    @GetMapping
    public ApiResponse<List<ComponentPluginDescriptor>> listPlugins() {
        List<ComponentPluginDescriptor> sorted = pluginRegistry.listDescriptors()
                .stream()
                .sorted(Comparator.comparing(ComponentPluginDescriptor::getTypeCode))
                .toList();
        return ApiResponse.ok(sorted);
    }

    @RequirePermission("admin:cluster:view")
    @GetMapping("/{typeCode}")
    public ApiResponse<ComponentPluginDescriptor> getPlugin(@PathVariable("typeCode") String typeCode) {
        ComponentPluginDescriptor descriptor = pluginRegistry.getDescriptor(typeCode)
                .orElseThrow(() -> new BdpException(
                        "PLUGIN_NOT_FOUND",
                        "No component plugin registered for typeCode: " + typeCode,
                        404
                ));
        return ApiResponse.ok(descriptor);
    }
}
