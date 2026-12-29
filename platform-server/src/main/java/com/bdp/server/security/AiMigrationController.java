package com.bdp.server.security;

import com.bdp.common.security.RequirePermission;

import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.api.ApiResponse;
import com.bdp.feature.ai.dto.AiSessionResponse;
import com.bdp.feature.ai.service.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ai/sessions")
public class AiMigrationController {
    private final AiFeatureDialogueService dialogue;
    private final AiOwnerIdentityResolver owners;
    private final SecurityActorContext actor;
    private final EnvironmentContextResolver environments;

    public AiMigrationController(AiFeatureDialogueService dialogue, AiOwnerIdentityResolver owners,
                                 SecurityActorContext actor, EnvironmentContextResolver environments) {
        this.dialogue = dialogue;
        this.owners = owners;
        this.actor = actor;
        this.environments = environments;
    }

    @RequirePermission("features:ai:dialogue")
    @PostMapping("/{sessionId}/claim")
    public ApiResponse<AiSessionResponse> claim(@PathVariable String sessionId, HttpServletRequest request) {
        var env = environments.resolveForMutation(request.getHeader("X-BDP-Environment"), null);
        return ApiResponse.ok(dialogue.claimLegacySession(env.environmentId(), sessionId,
                owners.resolveLegacyOwner(request), actor.currentUserId()));
    }

    @RequirePermission("features:ai:archive")
    @PostMapping("/archive-unclaimed")
    public ApiResponse<Integer> archive(HttpServletRequest request) {
        var env = environments.resolveForMutation(request.getHeader("X-BDP-Environment"), null);
        return ApiResponse.ok(dialogue.archiveUnclaimedLegacySessions(env.environmentId()));
    }
}
