package br.com.vertex.calendario;

/** Recebe fotos/vídeos do "Compartilhar" do Android e guarda no cofre. */
public class ShareActivity extends HostActivity {
    @Override
    protected String startPath() {
        return "/index.html?mode=share";
    }
}
