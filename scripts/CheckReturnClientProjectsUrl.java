import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;

class CheckReturnClientProjectsUrl {
    public static void main(String[] args) throws Exception {
        var service = Class.forName("com.mycompany.entapp.snowman.domain.service.impl.ClientServiceImpl");
        var setter = service.getDeclaredMethod("setProjectsUrl", String.class);
        setter.setAccessible(true);
        try {
            setter.invoke(service.getConstructor().newInstance(),
                new String(System.in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (InvocationTargetException e) {
            System.exit(1);
        }
    }
}
