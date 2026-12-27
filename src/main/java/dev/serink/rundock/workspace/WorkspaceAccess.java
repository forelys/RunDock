package dev.serink.rundock.workspace;

import dev.serink.rundock.execution.ExecutionStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods=false)
@Profile("node")
class WorkspaceAccess implements WebMvcConfigurer, HandlerInterceptor {
    private final Map<String,String> clients = new HashMap<>();
    private final JdbcTemplate db;

    WorkspaceAccess(ExecutionStore store, Environment env) {
        db = store.database();
        for (String pair : env.getRequiredProperty("rundock.clients").split(",",-1)) {
            var fields = pair.split(":",-1);
            if (fields.length != 2 || !fields[0].matches("[a-zA-Z0-9_-]{1,48}")
                    || !fields[1].matches("[a-zA-Z0-9_-]{32,128}") || clients.containsValue(fields[1])
                    || clients.putIfAbsent(fields[0],fields[1]) != null)
                throw new IllegalStateException("Invalid or duplicate RunDock client");
        }
    }

    static void bind(JdbcTemplate db, UUID id, String owner) {
        if (owner != null) db.update("INSERT INTO rundock_owner(workspace_id,client_id) VALUES(?,?)",
                id.toString(),owner);
    }

    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getDispatcherType() == jakarta.servlet.DispatcherType.ERROR) return true;
        var headers = request.getHeaders("Authorization");
        String auth = headers.hasMoreElements() ? headers.nextElement() : "";
        String owner = null;
        if (!headers.hasMoreElements() && auth.startsWith("Bearer ")) {
            byte[] supplied = auth.substring(7).getBytes(StandardCharsets.UTF_8);
            for (var entry : clients.entrySet())
                if (MessageDigest.isEqual(entry.getValue().getBytes(StandardCharsets.UTF_8),supplied))
                    owner = entry.getKey();
        }
        if (owner == null) {
            response.setHeader("WWW-Authenticate","Bearer");
            response.setStatus(401);
            return false;
        }
        // Use the route variables resolved by MVC, including for history and cancellation.
        var variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (variables instanceof Map<?,?> vars && vars.get("id") instanceof String id) {
            if (!id.matches("[0-9a-fA-F-]{36}") || !Boolean.TRUE.equals(db.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM rundock_owner WHERE workspace_id=? AND client_id=?)",
                    Boolean.class,id.toLowerCase(java.util.Locale.ROOT),owner))) {
                response.setStatus(404);
                return false;
            }
        }
        request.setAttribute("rundock.owner",owner);
        return true;
    }
}
