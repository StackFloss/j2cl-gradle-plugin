package org.treblereel.j2cl.gradle;


import org.gradle.api.NamedDomainObjectProvider;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.ResolvableConfiguration;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.attributes.Category;
import org.gradle.api.attributes.Usage;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.compile.JavaCompile;
import org.treblereel.j2cl.gradle.worker.ModuleDescriptor;

/**
 * {@code com.stackfloss.j2cl.library}: makes a project's main sources available to the J2CL builds of the projects
 * that depend on it. J2CL transpiles every project of the build from source, so each project that a J2CL application
 * depends on at runtime applies this plugin. It adds no compilation of its own.
 */
public class J2clLibraryPlugin implements Plugin<Project> {

    public static final String MODULE_TASK = "j2clModule";
    public static final String MODULE_ELEMENTS = "j2clModuleElements";
    public static final String COMPILE_ONLY_CLASSPATH = "j2clCompileOnlyClasspath";
    /** The {@link Usage} of the variant that publishes a project's {@link ModuleDescriptor}. */
    public static final String J2CL_MODULE_USAGE = "j2cl-module";

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(JavaPlugin.class);
        ObjectFactory objects = project.getObjects();
        SourceSet main = project.getExtensions().getByType(JavaPluginExtension.class)
                .getSourceSets().getByName(SourceSet.MAIN_SOURCE_SET_NAME);

        TaskProvider<J2clModuleTask> moduleTask = registerModuleTask(project, main, MODULE_TASK,
                COMPILE_ONLY_CLASSPATH, null);

        project.getConfigurations().consumable(MODULE_ELEMENTS, configuration -> {
            configuration.setDescription("The J2CL module descriptor of the main sources.");
            configuration.attributes(attributes -> {
                attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.class, J2CL_MODULE_USAGE));
                attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.class, Category.LIBRARY));
            });
            configuration.getOutgoing().artifact(moduleTask.flatMap(J2clModuleTask::getDescriptor));
        });
    }

    /**
     * Registers {@code taskName}, which describes {@code sourceSet}, and the resolvable {@code compileOnlyName} it
     * reads the source set's compile-only dependencies from.
     *
     * @param classifier null for the main sources, {@code test} for the test sources
     */
    static TaskProvider<J2clModuleTask> registerModuleTask(Project project, SourceSet sourceSet, String taskName,
                                                           String compileOnlyName, String classifier) {
        ObjectFactory objects = project.getObjects();
        Configuration compileClasspath = project.getConfigurations()
                .getByName(sourceSet.getCompileClasspathConfigurationName());
        Configuration annotationProcessor = project.getConfigurations()
                .getByName(sourceSet.getAnnotationProcessorConfigurationName());
        // Maven's "provided" scope: the compile-only dependencies with their runtime dependencies, as jars, so a
        // processor declared there has its libraries and its service file is visible.
        NamedDomainObjectProvider<ResolvableConfiguration> compileOnlyClasspath = project.getConfigurations()
                .resolvable(compileOnlyName, configuration -> {
                    configuration.setDescription("Compile-only dependencies of source set '" + sourceSet.getName()
                            + "', resolved for running annotation processors.");
                    configuration.extendsFrom(project.getConfigurations()
                            .getByName(sourceSet.getCompileOnlyConfigurationName()));
                    Configuration compileOnlyApi = project.getConfigurations()
                            .findByName(sourceSet.getCompileOnlyApiConfigurationName());
                    if (compileOnlyApi != null) {
                        configuration.extendsFrom(compileOnlyApi);
                    }
                    configuration.attributes(attributes -> J2clPlugin.javaRuntime(attributes, objects));
                });
        TaskProvider<JavaCompile> compileJava = project.getTasks()
                .named(sourceSet.getCompileJavaTaskName(), JavaCompile.class);
        // Not under build/j2cl/test: that's j2clTest's output directory.
        String descriptorPath = "j2cl/" + (classifier == null ? "" : "module-" + classifier + "/")
                + ModuleDescriptor.FILE_NAME;

        return project.getTasks().register(taskName, J2clModuleTask.class, task -> {
            task.setGroup("j2cl");
            task.setDescription("Describes the " + sourceSet.getName() + " sources of this project for J2CL.");
            task.getModuleGroup().set(project.provider(() -> String.valueOf(project.getGroup())));
            task.getModuleName().set(project.getName());
            task.getModuleVersion().set(project.provider(() -> String.valueOf(project.getVersion())));
            task.getModuleClassifier().set(classifier);
            task.getSourceDirs().from(sourceSet.getJava().getSourceDirectories());
            task.getResourceDirs().from(project.getTasks().named(sourceSet.getProcessResourcesTaskName()));
            // External jars only: the projects of the build are transpiled from source, not compiled by javac.
            task.getCompileClasspath().from(compileClasspath.getIncoming().artifactView(view -> view
                    .componentFilter(id -> !(id instanceof ProjectComponentIdentifier))).getFiles());
            task.getCompileOnlyClasspath().from(compileOnlyClasspath);
            task.getAnnotationProcessorPath().from(annotationProcessor);
            // A plain provider: mapping the task provider would make this task depend on compileJava.
            task.getCompilerArgs().set(project.provider(() -> compileJava.get().getOptions().getCompilerArgs()));
            task.getDescriptor().set(project.getLayout().getBuildDirectory().file(descriptorPath));
        });
    }
}
