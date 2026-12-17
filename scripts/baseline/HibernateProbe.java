import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ProjectDao;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

public class HibernateProbe {
    public static void main(String[] args) {
        try (GenericXmlApplicationContext context = new GenericXmlApplicationContext()) {
            context.load("classpath:META-INF/application-context-db.xml");
            new ClassPathBeanDefinitionScanner(context).scan("com.mycompany.entapp.snowman.infrastructure.db.dao.impl");
            PropertySourcesPlaceholderConfigurer placeholders = new PropertySourcesPlaceholderConfigurer();
            placeholders.setLocation(new ClassPathResource("application.properties"));
            context.addBeanFactoryPostProcessor(placeholders);
            context.refresh();
            PlatformTransactionManager manager = context.getBean(PlatformTransactionManager.class);
            TransactionStatus transaction = manager.getTransaction(new DefaultTransactionDefinition());
            try {
                Client client = context.getBean(ClientDao.class).getClient(1);
                Project project = context.getBean(ProjectDao.class).retrieveProject(1);
                if (client == null || client.getId() != 1 || project == null || project.getId() != 1) {
                    throw new IllegalStateException("Expected Liquibase seed rows for client and project");
                }
                System.out.println("HIBERNATE: real ClientDao and ProjectDao read seeded IDs under explicit transaction");
            } finally {
                manager.rollback(transaction);
            }
        }
    }
}
