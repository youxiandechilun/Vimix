package com.vimix.common.auth;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import org.springframework.core.MethodParameter;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/** 将拦截器解析出的身份注入 Controller 参数。 */
@Component
public class PrincipalArgumentResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        Class<?> type = parameter.getParameterType();
        return type == CurrentUser.class || type == AdminPrincipal.class;
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
        String key = parameter.getParameterType() == CurrentUser.class
                ? AuthInterceptor.USER_ATTR : AuthInterceptor.ADMIN_ATTR;
        Object value = webRequest.getAttribute(key, RequestAttributes.SCOPE_REQUEST);
        if (value == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        return value;
    }
}
