package cn.zhishi.common;

import cn.zhishi.account.AuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class SecurityConfig {
    /** 密码被重置后、设置新密码前，仅放行这几个接口（改密、登出、读取本人信息） */
    private static final Set<String> PASSWORD_CHANGE_ALLOWED = Set.of(
        "PUT /api/v1/auth/password", "POST /api/v1/auth/logout", "GET /api/v1/users/me", "GET /api/v1/profile");

    @Bean
    PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,AuthService auth,ObjectMapper json,
                                           @Value("${app.cors.allowed-origins}") String origins) throws Exception {
        var cors=new UrlBasedCorsConfigurationSource();
        var configuration=new CorsConfiguration();
        configuration.setAllowedOrigins(Arrays.stream(origins.split(",")).map(String::strip).filter(s->!s.isBlank()).toList());
        configuration.setAllowedMethods(List.of("GET","HEAD","POST","PUT","PATCH","DELETE","OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization","Content-Type","X-Request-Id","X-Class-Id"));
        configuration.setExposedHeaders(List.of(ApiSupport.REQUEST_ID));
        cors.registerCorsConfiguration("/api/**",configuration);

        return http.csrf(AbstractHttpConfigurer::disable)
            .cors(c->c.configurationSource(cors))
            .sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(rules->rules
                .requestMatchers(HttpMethod.GET,"/api/v1/health","/api/v1/ready").permitAll()
                .requestMatchers(HttpMethod.HEAD,"/api/v1/health","/api/v1/ready").permitAll()
                .requestMatchers(HttpMethod.POST,"/api/v1/auth/register","/api/v1/auth/login","/api/v1/auth/refresh","/api/v1/auth/password-setup").permitAll()
                .requestMatchers("/api/v1/admin/**").hasAnyRole("TEACHER","ADMIN")
                .requestMatchers(HttpMethod.DELETE,"/api/v1/settings/sessions").authenticated()
                .requestMatchers(HttpMethod.POST,"/api/v1/images").hasRole("STUDENT")
                // 教师/管理员在工作台可参与公开成果的点赞与评论；发布成果仍仅限学生
                .requestMatchers(HttpMethod.PUT,"/api/v1/posts/*/likes").hasAnyRole("STUDENT","TEACHER","ADMIN")
                .requestMatchers(HttpMethod.POST,"/api/v1/posts/*/comments").hasAnyRole("STUDENT","TEACHER","ADMIN")
                .requestMatchers("/api/v1/recitations","/api/v1/recitations/**","/api/v1/weak-points","/api/v1/studies","/api/v1/studies/**",
                    "/api/v1/posts/**","/api/v1/library/**","/api/v1/learning-plan/**","/api/v1/reviews/**",
                    "/api/v1/overview/**","/api/v1/ai/**","/api/v1/notices/**","/api/v1/settings/**").hasRole("STUDENT")
                .requestMatchers("/api/**").authenticated()
                .anyRequest().permitAll())
            .exceptionHandling(errors->errors
                .authenticationEntryPoint((req,res,ex)->write(json,res,401,"UNAUTHENTICATED","请先登录"))
                .accessDeniedHandler((req,res,ex)->write(json,res,403,"FORBIDDEN","没有操作权限")))
            .addFilterBefore(new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)
                        throws IOException,ServletException {
                    var current=java.util.Optional.<cn.zhishi.account.CurrentUser>empty();
                    String header=req.getHeader("Authorization");
                    if (header!=null && header.regionMatches(true,0,"Bearer ",0,7)) {
                        current=auth.authenticate(header.substring(7).strip());
                        current.ifPresent(user->
                            SecurityContextHolder.getContext().setAuthentication(
                                new UsernamePasswordAuthenticationToken(user,null,
                                    List.of(new SimpleGrantedAuthority("ROLE_"+user.role())))));
                    }
                    String path=RequestPaths.withinContext(req);
                    boolean mustChange=current.map(user->user.mustChangePassword()).orElse(false)
                        && !PASSWORD_CHANGE_ALLOWED.contains(req.getMethod()+" "+path);
                    if (mustChange) {
                        write(json,res,403,"PASSWORD_CHANGE_REQUIRED","密码已被重置，请先设置新密码");
                        return;
                    }
                    chain.doFilter(req,res);
                }
            },AnonymousAuthenticationFilter.class)
            .build();
    }

    private static void write(ObjectMapper json,HttpServletResponse response,int status,String code,String message) throws IOException {
        String id=response.getHeader(ApiSupport.REQUEST_ID);
        if (id==null) id=java.util.UUID.randomUUID().toString();
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader(ApiSupport.REQUEST_ID,id);
        var body=new LinkedHashMap<String,Object>();
        body.put("code",code);
        body.put("message",message);
        body.put("data",null);
        body.put("requestId",id);
        json.writeValue(response.getWriter(),body);
    }
}
